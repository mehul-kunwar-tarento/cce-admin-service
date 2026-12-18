package org.openphc.cce.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.client.GatewaySyncClient;
import org.openphc.cce.admin.client.GatewaySyncException;
import org.openphc.cce.admin.security.TestTokens;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.support.KeycloakRoles;
import org.openphc.cce.admin.support.KeycloakTestContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * PUT /roles/{id}/permissions and the gateway sync, with real commits: whether the rows were committed before
 * the sync, and kept after a failed one, can't be seen inside a test transaction. Each test cleans up after
 * itself.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class RolePermissionSyncTest {

	private static final String BODY = "{\"permissions\": ["
			+ "{\"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/me/menus\"},"
			+ "{\"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/users\"}]}";

	@Container
	@ServiceConnection
	static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

	static TestTokens tokens = new TestTokens();

	@DynamicPropertySource
	static void settings(DynamicPropertyRegistry registry) {
		registry.add("JWT_ISSUER", () -> TestTokens.ISSUER);
		registry.add("JWT_AUDIENCE", () -> TestTokens.AUDIENCE);
		registry.add("KEYCLOAK_BASE_URL", KeycloakTestContainer::baseUrl);
		registry.add("KEYCLOAK_CLIENT_SECRET", () -> KeycloakTestContainer.CLIENT_SECRET);
		registry.add("GATEWAY_BASE_URL", () -> "http://127.0.0.1:2");
		registry.add("JWT_JWK_SET_URI", tokens::jwkSetUri);
	}

	@AfterAll
	static void stopJwksServer() {
		tokens.stop();
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private KeycloakClient keycloakClient;

	@Autowired
	private DataSource dataSource;

	@Autowired
	private ObjectMapper objectMapper;

	@MockitoBean
	private GatewaySyncClient gatewaySyncClient;

	private UUID roleId;

	@BeforeEach
	void insertAdminAndRole() {
		jdbc.update("INSERT INTO users (keycloak_id, username, email, status) VALUES (?, ?, ?, ?)",
				"kc-admin", "admin", "admin@x.com", "ACTIVE");
		roleId = KeycloakRoles.create(keycloakClient, "NURSE", "Nurse", null);
		jdbc.update("INSERT INTO api_permissions (permission_name, http_method, uri_pattern)"
				+ " VALUES ('NURSE', 'GET', '/admin/v1/me/menus')");
	}

	@AfterEach
	void removeTestRows() {
		jdbc.update("DELETE FROM audit_log");
		jdbc.update("DELETE FROM api_permissions WHERE permission_name = 'NURSE'");
		keycloakClient.deleteRealmRole(roleId.toString());
		jdbc.update("DELETE FROM users");
	}

	@Test
	void syncRunsAfterCommit() throws Exception {
		// What the gateway would see when it is called: it reads over a connection of its own
		List<List<String>> rowsSeenByGateway = new ArrayList<>();
		doAnswer(call -> {
			rowsSeenByGateway.add(committedPatternsOf("NURSE"));
			return null;
		}).when(gatewaySyncClient).sync(any(UUID.class));

		mockMvc.perform(putPermissions()).andExpect(status().isOk());

		assertThat(rowsSeenByGateway).containsExactly(List.of("/admin/v1/me/menus", "/admin/v1/users"));
	}

	@Test
	void failedSyncIs502AndKeepsEverything() throws Exception {
		List<String> reasons = new ArrayList<>();
		reasons.add("Gateway reloaded its rules, but Keycloak role sync failed for: NURSE.");
		reasons.add("Gateway sync error: Keycloak is down.");
		reasons.add("Gateway not reachable at http://127.0.0.1:2.");
		reasons.add("Gateway did not answer within 10s.");

		for (String reason : reasons) {
			doThrow(new GatewaySyncException(reason)).when(gatewaySyncClient).sync(any(UUID.class));

			String body = mockMvc.perform(putPermissions())
					.andExpect(status().isBadGateway())
					.andReturn().getResponse().getContentAsString();

			JsonNode error = objectMapper.readTree(body).path("error");
			assertThat(error.path("code").asText()).isEqualTo("KEYCLOAK_SYNC_FAILED");
			assertThat(error.path("message").asText()).isEqualTo(
					"Permissions saved. " + reason + " Retry with POST /admin/v1/roles/" + roleId + "/sync.");
			assertThat(committedPatternsOf("NURSE")).as("the new rows stay")
					.containsExactly("/admin/v1/me/menus", "/admin/v1/users");
			Integer auditRows = jdbc.queryForObject("SELECT count(*) FROM audit_log"
					+ " WHERE action = 'ROLE_PERMISSIONS_UPDATED' AND entity_id = ?", Integer.class, roleId.toString());
			assertThat(auditRows).as("the audit row stays").isEqualTo(1);

			removeTestRows();
			insertAdminAndRole();
		}
	}

	private RequestBuilder putPermissions() {
		return put("/admin/v1/roles/" + roleId + "/permissions")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(BODY);
	}

	/** The set's patterns, oldest first, over a fresh connection, which sees only committed rows. */
	private List<String> committedPatternsOf(String name) throws Exception {
		List<String> patterns = new ArrayList<>();
		try (Connection connection = dataSource.getConnection();
				PreparedStatement statement = connection.prepareStatement(
						"SELECT uri_pattern FROM api_permissions WHERE permission_name = ? ORDER BY id")) {
			statement.setString(1, name);
			try (ResultSet result = statement.executeQuery()) {
				while (result.next()) {
					patterns.add(result.getString(1));
				}
			}
		}
		return patterns;
	}
}
