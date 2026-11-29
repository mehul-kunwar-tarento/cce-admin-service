package org.openphc.cce.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.client.GatewaySyncClient;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.security.TestTokens;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.persistence.EntityManager;

/**
 * /admin/v1/me called the way a console calls it: a signed token, an ACTIVE local user, the real seed.
 * Each test runs in a transaction that is rolled back, so tests never see each other's rows.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class MeControllerTest {

	@Container
	@ServiceConnection
	static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

	static TestTokens tokens = new TestTokens();

	@DynamicPropertySource
	static void settings(DynamicPropertyRegistry registry) {
		registry.add("JWT_ISSUER", () -> TestTokens.ISSUER);
		registry.add("JWT_AUDIENCE", () -> TestTokens.AUDIENCE);
		registry.add("KEYCLOAK_BASE_URL", () -> "http://test-keycloak");
		registry.add("KEYCLOAK_CLIENT_SECRET", () -> "test-secret");
		registry.add("GATEWAY_BASE_URL", () -> "http://test-gateway");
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
	private ObjectMapper objectMapper;

	@Autowired
	private EntityManager entityManager;

	// No gateway or Keycloak in tests; /me must never call either
	@MockitoBean
	private GatewaySyncClient gatewaySyncClient;

	@MockitoBean
	private KeycloakClient keycloakClient;

	// ---- GET /me ----

	@Test
	void meHasTheProfileFields() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", "District 7");
		// Given out of A-Z order, so a missing sort shows
		giveRole(aliceId, insertRole("NURSE"));
		giveRole(aliceId, insertRole("DOCTOR"));

		Map<String, Object> expected = new HashMap<>();
		expected.put("id", aliceId.toString());
		expected.put("username", "alice");
		expected.put("email", "alice@x.com");
		expected.put("firstName", "Alice");
		expected.put("lastName", "Smith");
		expected.put("roles", List.of("DOCTOR", "NURSE"));
		expected.put("facilityScope", "District 7");

		getMe("kc-alice")
				.andExpect(status().isOk())
				.andExpect(content().json(objectMapper.writeValueAsString(Map.of("data", expected)),
						JsonCompareMode.STRICT));
	}

	@Test
	void userWithoutRolesHasEmptyList() throws Exception {
		insertUser("kc-alice", "alice", null);

		getMe("kc-alice")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.roles").isArray())
				.andExpect(jsonPath("$.data.roles").isEmpty())
				.andExpect(jsonPath("$.data.facilityScope").value((Object) null));
	}

	@Test
	void rolesComeFromTheDatabaseNotTheToken() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		giveRole(aliceId, insertRole("NURSE"));
		String token = tokens.forUserWithClaim("kc-alice", "realm_access", Map.of("roles", List.of("SUPER_ADMIN")));

		mockMvc.perform(get("/admin/v1/me").header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.roles").value(contains("NURSE")));
	}

	@Test
	void noAuditRowAndNoKeycloakCall() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		giveRole(aliceId, insertRole("NURSE"));

		getMe("kc-alice").andExpect(status().isOk());

		entityManager.flush();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
		verifyNoInteractions(keycloakClient, gatewaySyncClient);
	}

	// ---- helpers ----

	private ResultActions getMe(String keycloakId) throws Exception {
		return mockMvc.perform(get("/admin/v1/me").header("Authorization", "Bearer " + tokens.forUser(keycloakId)));
	}

	private UUID insertUser(String keycloakId, String username, String facilityScope) {
		return jdbc.queryForObject("INSERT INTO users (keycloak_id, username, email, first_name, last_name, status,"
				+ " facility_scope) VALUES (?, ?, ?, 'Alice', 'Smith', 'ACTIVE', ?) RETURNING id", UUID.class,
				keycloakId, username, username + "@x.com", facilityScope);
	}

	private UUID insertRole(String name) {
		return jdbc.queryForObject("INSERT INTO roles (name, display_name) VALUES (?, ?) RETURNING id",
				UUID.class, name, name);
	}

	private void giveRole(UUID userId, UUID roleId) {
		jdbc.update("INSERT INTO user_roles (user_id, role_id) VALUES (?, ?)", userId, roleId);
	}
}
