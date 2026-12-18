package org.openphc.cce.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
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
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.security.TestTokens;
import org.openphc.cce.admin.client.KeycloakException;
import org.openphc.cce.admin.support.KeycloakRoles;
import org.openphc.cce.admin.support.KeycloakTestContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.RequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * DELETE /roles and the gateway sync, with real commits: whether the rows were gone before the sync, kept
 * gone after a failed one, and what a user added in between does, can't be seen inside a test transaction.
 * Each test cleans up after itself.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class RoleDeleteSyncTest {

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
	private DataSource dataSource;

	@MockitoBean
	private GatewaySyncClient gatewaySyncClient;

	// The real client, so a test can make Keycloak refuse the delete
	@MockitoSpyBean
	private KeycloakClient keycloakClient;


	private UUID roleId;

	@BeforeEach
	void insertAdminAndRole() {
		jdbc.update("INSERT INTO users (keycloak_id, username, email, status) VALUES (?, ?, ?, ?)",
				"kc-admin", "admin", "admin@x.com", "ACTIVE");
		roleId = KeycloakRoles.create(keycloakClient, "FACILITY_ADMIN", "Facility admin", null);
		jdbc.update("INSERT INTO api_permissions (permission_name, http_method, uri_pattern)"
				+ " VALUES ('FACILITY_ADMIN', 'GET', '/admin/v1/me/menus')");
	}

	@AfterEach
	void removeTestRows() {
		jdbc.update("DELETE FROM audit_log");
		jdbc.update("DELETE FROM user_roles");
		jdbc.update("DELETE FROM api_permissions WHERE permission_name = 'FACILITY_ADMIN'");
		keycloakClient.deleteRealmRole(roleId.toString());
		jdbc.update("DELETE FROM users");
	}

	@Test
	void syncRunsAfterCommit() throws Exception {
		// What the gateway would see when it is called: it reads over a connection of its own
		List<Integer> rowsSeenByGateway = new ArrayList<>();
		doAnswer(call -> {
			rowsSeenByGateway.add(committedRowsOf("FACILITY_ADMIN"));
			return null;
		}).when(gatewaySyncClient).sync(any(UUID.class));

		mockMvc.perform(deleteRole()).andExpect(status().isNoContent());

		assertThat(rowsSeenByGateway).containsExactly(0);
	}

	@Test
	void failedSyncIs502AndTheDeleteStays() throws Exception {
		doThrow(new GatewaySyncException("Gateway not reachable at http://127.0.0.1:2."))
				.when(gatewaySyncClient).sync(any(UUID.class));

		mockMvc.perform(deleteRole())
				.andExpect(status().isBadGateway())
				.andExpect(content().json("{\"error\":{\"code\":\"KEYCLOAK_SYNC_FAILED\",\"message\":\"Role deleted."
						+ " Gateway sync failed: Gateway not reachable at http://127.0.0.1:2. The gateway keeps the rules of"
						+ " FACILITY_ADMIN until the next successful sync of any role; no token carries the role any"
						+ " more.\"}}", JsonCompareMode.STRICT));

		assertThat(keycloakClient.findRealmRoleByName("FACILITY_ADMIN")).isEmpty();
		assertThat(committedRowsOf("FACILITY_ADMIN")).isZero();
		assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'ROLE_DELETED'")).isEqualTo(1);
	}

	@Test
	void keycloakFailureOnDeleteIs502AndNothingChanged() throws Exception {
		doThrow(new KeycloakException("Keycloak at x: could not delete realm role " + roleId + ": ", "Connection refused",
				null)).when(keycloakClient).deleteRealmRole(roleId.toString());

		mockMvc.perform(deleteRole())
				.andExpect(status().isBadGateway())
				.andExpect(content().json("{\"error\":{\"code\":\"KEYCLOAK_SYNC_FAILED\","
						+ "\"message\":\"Keycloak error: Connection refused.\"}}", JsonCompareMode.STRICT));
		reset(keycloakClient);

		// The database part was rolled back: rows and role are still there, no audit row, no sync
		assertThat(committedRowsOf("FACILITY_ADMIN")).isEqualTo(1);
		assertThat(keycloakClient.findRealmRoleByName("FACILITY_ADMIN")).isPresent();
		assertThat(count("SELECT count(*) FROM audit_log")).isZero();
		verifyNoInteractions(gatewaySyncClient);
	}

	private RequestBuilder deleteRole() {
		return delete("/admin/v1/roles/" + roleId).header("Authorization", "Bearer " + tokens.forUser("kc-admin"));
	}

	/** Counts the role's permission rows over a fresh connection, which sees only committed rows. */
	private int committedRowsOf(String name) throws Exception {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement();
				ResultSet result = statement.executeQuery(
						"SELECT count(*) FROM api_permissions WHERE permission_name = '" + name + "'")) {
			result.next();
			return result.getInt(1);
		}
	}

	private int count(String sql) {
		return jdbc.queryForObject(sql, Integer.class);
	}
}
