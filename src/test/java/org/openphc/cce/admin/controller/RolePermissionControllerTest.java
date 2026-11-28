package org.openphc.cce.admin.controller;

import static org.hamcrest.Matchers.contains;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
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

/**
 * /admin/v1/roles/{id}/permissions called the way a client calls it: a signed token, an ACTIVE local user,
 * the real seed. Each test runs in a transaction that is rolled back, so tests never see each other's rows.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class RolePermissionControllerTest {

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

	// No gateway or Keycloak in tests
	@MockitoBean
	private GatewaySyncClient gatewaySyncClient;

	@MockitoBean
	private KeycloakClient keycloakClient;

	@BeforeEach
	void insertAdmin() {
		jdbc.update("INSERT INTO users (keycloak_id, username, email, status) VALUES (?, ?, ?, ?)",
				"kc-admin", "admin", "admin@x.com", "ACTIVE");
	}

	// ---- GET /roles/{id}/permissions ----

	@Test
	void rowsAreInIdOrderWithEveryField() throws Exception {
		UUID id = insertRole("NURSE");
		long usersRow = insertPermission("NURSE", "GET", "/admin/v1/users", "See users", "Users");
		long sidebarRow = insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		List<Map<String, Object>> rows = new ArrayList<>();
		rows.add(row(usersRow, "GET", "/admin/v1/users", "See users", "Users"));
		rows.add(row(sidebarRow, "GET", "/admin/v1/me/menus", null, null));
		getPermissions(id.toString())
				.andExpect(status().isOk())
				.andExpect(content().json(objectMapper.writeValueAsString(Map.of("data", rows)),
						JsonCompareMode.STRICT));
	}

	@Test
	void otherPermissionSetsAreNotShown() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("COLLECTOR_EVENTS_WRITE", "POST", "/v1/events/**", null, null);
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		getPermissions(id.toString())
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].uriPattern").value(contains("/admin/v1/me/menus")));
	}

	@Test
	void superAdminShowsItsSeedRows() throws Exception {
		UUID superAdminId = jdbc.queryForObject("SELECT id FROM roles WHERE name = 'SUPER_ADMIN'", UUID.class);

		getPermissions(superAdminId.toString())
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].httpMethod").value(contains("GET", "POST", "PUT", "PATCH", "DELETE")))
				.andExpect(jsonPath("$.data[*].uriPattern").value(contains("/admin/v1/**", "/admin/v1/**",
						"/admin/v1/**", "/admin/v1/**", "/admin/v1/**")));
	}

	@Test
	void unknownRoleIs404() throws Exception {
		getPermissions("00000000-0000-0000-0000-000000000001")
				.andExpect(status().isNotFound())
				.andExpect(content().json(errorJson("ROLE_NOT_FOUND",
						"No role with id 00000000-0000-0000-0000-000000000001."), JsonCompareMode.STRICT));
	}

	@Test
	void roleIdThatIsNotAUuidIs400() throws Exception {
		getPermissions("abc")
				.andExpect(status().isBadRequest())
				.andExpect(content().json(errorJson("VALIDATION_ERROR", "Invalid request: id has an invalid value."),
						JsonCompareMode.STRICT));
	}

	@Test
	void noGatewayCall() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		getPermissions(id.toString()).andExpect(status().isOk());

		verifyNoInteractions(gatewaySyncClient);
	}

	// ---- helpers ----

	private ResultActions getPermissions(String roleId) throws Exception {
		return mockMvc.perform(get("/admin/v1/roles/" + roleId + "/permissions")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin")));
	}

	private UUID insertRole(String name) {
		return jdbc.queryForObject("INSERT INTO roles (name, display_name) VALUES (?, ?) RETURNING id",
				UUID.class, name, name);
	}

	/** Inserts one row and returns its id. */
	private long insertPermission(String name, String method, String pattern, String description,
			String category) {
		return jdbc.queryForObject("INSERT INTO api_permissions (permission_name, http_method, uri_pattern,"
				+ " description, resource_category) VALUES (?, ?, ?, ?, ?) RETURNING id", Long.class, name, method,
				pattern, description, category);
	}

	/** One reply row; a HashMap because Map.of refuses null values. */
	private Map<String, Object> row(long id, String method, String pattern, String description, String category) {
		Map<String, Object> row = new HashMap<>();
		row.put("id", id);
		row.put("httpMethod", method);
		row.put("uriPattern", pattern);
		row.put("description", description);
		row.put("resourceCategory", category);
		return row;
	}

	private String errorJson(String code, String message) throws Exception {
		return objectMapper.writeValueAsString(Map.of("error", Map.of("code", code, "message", message)));
	}
}
