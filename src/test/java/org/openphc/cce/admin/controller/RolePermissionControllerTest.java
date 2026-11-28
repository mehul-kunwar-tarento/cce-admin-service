package org.openphc.cce.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.audit.AuditAction;
import org.openphc.cce.admin.audit.AuditAssert;
import org.openphc.cce.admin.client.GatewaySyncClient;
import org.openphc.cce.admin.client.GatewaySyncException;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.security.TestTokens;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.persistence.EntityManager;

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

	@Autowired
	private EntityManager entityManager;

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

	// ---- PUT /roles/{id}/permissions: saved ----

	@Test
	void savesTheRowsUnderTheRoleName() throws Exception {
		UUID id = insertRole("NURSE");
		long oldRow = insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		putPermissions(id.toString(), "{\"permissions\": ["
				+ "{\"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/me/menus\"},"
				+ "{\"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/users\", \"description\": \"See users\","
				+ " \"resourceCategory\": \"Users\"},"
				+ "{\"httpMethod\": \"POST\", \"uriPattern\": \"/admin/v1/roles\"}]}")
				.andExpect(status().isOk());
		sendPendingWrites();

		List<Long> ids = rowIds("NURSE");
		assertThat(ids).hasSize(3);
		List<Map<String, Object>> saved = new ArrayList<>();
		saved.add(row(ids.get(0), "GET", "/admin/v1/me/menus", null, null));
		saved.add(row(ids.get(1), "GET", "/admin/v1/users", "See users", "Users"));
		saved.add(row(ids.get(2), "POST", "/admin/v1/roles", null, null));
		assertThat(ids).doesNotContain(oldRow);

		// The reply: the rows as now stored, in the order sent
		getPermissions(id.toString())
				.andExpect(content().json(objectMapper.writeValueAsString(Map.of("data", saved)),
						JsonCompareMode.STRICT));

		// The audit row: before and after, sorted by path, then method
		AuditAssert.exactlyOneRow(jdbc, AuditAction.ROLE_PERMISSIONS_UPDATED, id.toString());
		Map<String, Object> audit = jdbc.queryForMap("SELECT entity_type, before::text AS before,"
				+ " after::text AS after FROM audit_log WHERE entity_id = ?", id.toString());
		assertThat(audit.get("entity_type")).isEqualTo("ROLE");
		List<Map<String, Object>> before = new ArrayList<>();
		before.add(row(oldRow, "GET", "/admin/v1/me/menus", null, null));
		List<Map<String, Object>> after = new ArrayList<>();
		after.add(saved.get(0));
		after.add(saved.get(2));
		after.add(saved.get(1));
		assertThat(objectMapper.readTree((String) audit.get("before")))
				.isEqualTo(asJson(Map.of("permissions", before)));
		assertThat(objectMapper.readTree((String) audit.get("after")))
				.isEqualTo(asJson(Map.of("permissions", after)));

		verify(gatewaySyncClient, times(1)).sync(id);
	}

	@Test
	void replyIsTheSavedRowsInTheOrderSent() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		putPermissions(id.toString(), body("GET /admin/v1/users", "GET /admin/v1/me/menus", "DELETE /admin/v1/x"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].uriPattern").value(
						contains("/admin/v1/users", "/admin/v1/me/menus", "/admin/v1/x")));
		sendPendingWrites();

		List<Long> ids = rowIds("NURSE");
		getPermissions(id.toString())
				.andExpect(jsonPath("$.data[*].id").value(contains(ids.get(0).intValue(), ids.get(1).intValue(),
						ids.get(2).intValue())));
	}

	@Test
	void cleanedValuesAreStored() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		putPermissions(id.toString(), "{\"permissions\": ["
				+ "{\"httpMethod\": \" get \", \"uriPattern\": \" /admin/v1/me/menus \", \"description\": \" \"},"
				+ "{\"httpMethod\": \"post\", \"uriPattern\": \"/admin/v1/users\"}]}")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].httpMethod").value(contains("GET", "POST")))
				.andExpect(jsonPath("$.data[0].uriPattern").value("/admin/v1/me/menus"))
				.andExpect(jsonPath("$.data[0].description").doesNotExist());
	}

	@Test
	void permissionNameInTheBodyIsIgnored() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		putPermissions(id.toString(), "{\"permissions\": ["
				+ "{\"permissionName\": \"OTHER\", \"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/me/menus\"},"
				+ "{\"permissionName\": \"OTHER\", \"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/users\"}]}")
				.andExpect(status().isOk());
		sendPendingWrites();

		assertThat(rowIds("NURSE")).hasSize(2);
		assertThat(rowIds("OTHER")).isEmpty();
	}

	@Test
	void otherPermissionSetsAreLeftAlone() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);
		// An old date, so a row that was deleted and inserted again would show a new one
		Timestamp longAgo = Timestamp.valueOf("2020-01-01 00:00:00");
		long collectorRow = jdbc.queryForObject("INSERT INTO api_permissions (permission_name, http_method,"
				+ " uri_pattern, created_at, updated_at) VALUES ('COLLECTOR_EVENTS_WRITE', 'POST', '/v1/events/**',"
				+ " ?, ?) RETURNING id", Long.class, longAgo, longAgo);

		putPermissions(id.toString(), body("GET /admin/v1/users", "GET /admin/v1/me/menus"))
				.andExpect(status().isOk());
		sendPendingWrites();

		Map<String, Object> collector = jdbc.queryForMap("SELECT id, created_at, updated_at FROM api_permissions"
				+ " WHERE permission_name = 'COLLECTOR_EVENTS_WRITE'");
		assertThat(collector.get("id")).isEqualTo(collectorRow);
		assertThat(collector.get("created_at")).isEqualTo(longAgo);
		assertThat(collector.get("updated_at")).isEqualTo(longAgo);
		assertThat(rowIds("SUPER_ADMIN")).hasSize(5);
	}

	@Test
	void wildcardPatternsKeepTheSidebar() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		putPermissions(id.toString(), body("GET /admin/v1/me/*")).andExpect(status().isOk());
		putPermissions(id.toString(), body("GET /admin/v1/**")).andExpect(status().isOk());
		sendPendingWrites();

		getPermissions(id.toString()).andExpect(jsonPath("$.data[*].uriPattern").value(contains("/admin/v1/**")));
	}

	@Test
	void repeatsAreSavedOnceAndTheFirstIsKept() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		putPermissions(id.toString(), "{\"permissions\": ["
				+ "{\"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/me/menus\"},"
				+ "{\"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/users\", \"description\": \"See users\"},"
				+ "{\"httpMethod\": \"get\", \"uriPattern\": \"/admin/v1/users \", \"description\": \"List users\"},"
				+ "{\"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/me/menus\"}]}")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].uriPattern").value(contains("/admin/v1/me/menus", "/admin/v1/users")))
				.andExpect(jsonPath("$.data[1].description").value("See users"));
	}

	@Test
	void sameListInAnotherOrderWritesNothing() throws Exception {
		UUID id = insertRole("NURSE");
		Timestamp longAgo = Timestamp.valueOf("2020-01-01 00:00:00");
		long sidebarRow = insertPermissionAt("NURSE", "GET", "/admin/v1/me/menus", null, longAgo);
		long usersRow = insertPermissionAt("NURSE", "GET", "/admin/v1/users", "See users", longAgo);

		List<Map<String, Object>> current = new ArrayList<>();
		current.add(row(sidebarRow, "GET", "/admin/v1/me/menus", null, null));
		current.add(row(usersRow, "GET", "/admin/v1/users", "See users", null));
		putPermissions(id.toString(), "{\"permissions\": ["
				+ "{\"httpMethod\": \" get \", \"uriPattern\": \"/admin/v1/users\", \"description\": \"See users\"},"
				+ "{\"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/me/menus\", \"description\": \"\"}]}")
				.andExpect(status().isOk())
				.andExpect(content().json(objectMapper.writeValueAsString(Map.of("data", current)),
						JsonCompareMode.STRICT));
		sendPendingWrites();

		assertThat(rowIds("NURSE")).containsExactly(sidebarRow, usersRow);
		assertThat(jdbc.queryForList("SELECT created_at FROM api_permissions WHERE permission_name = 'NURSE'",
				Timestamp.class)).containsOnly(longAgo);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
		verifyNoInteractions(gatewaySyncClient);
	}

	@Test
	void noteOnlyChangeIsSavedAndSynced() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);
		insertPermission("NURSE", "GET", "/admin/v1/users", "See users", null);

		putPermissions(id.toString(), "{\"permissions\": ["
				+ "{\"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/me/menus\"},"
				+ "{\"httpMethod\": \"GET\", \"uriPattern\": \"/admin/v1/users\", \"description\": \"View users\"}]}")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[1].description").value("View users"));
		sendPendingWrites();

		AuditAssert.exactlyOneRow(jdbc, AuditAction.ROLE_PERMISSIONS_UPDATED, id.toString());
		verify(gatewaySyncClient, times(1)).sync(id);
	}

	// ---- PUT /roles/{id}/permissions: refused ----

	@Test
	void emptyListIs400() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		expectPutRejected(id.toString(), "{\"permissions\": []}", 400, "VALIDATION_ERROR",
				"A role needs at least one permission: GET /admin/v1/me/menus, so its users can load their sidebar."
						+ " Nothing was changed.");
		assertThat(rowIds("NURSE")).hasSize(1);
	}

	@Test
	void listWithoutTheSidebarRowIs400() throws Exception {
		UUID id = insertRole("NURSE");
		long sidebarRow = insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		// A POST to the sidebar path, or a GET elsewhere, does not let the sidebar call through
		expectPutRejected(id.toString(), body("POST /admin/v1/me/menus", "GET /admin/v1/users"), 400,
				"VALIDATION_ERROR", "Every role must keep GET /admin/v1/me/menus, or its users cannot load their"
						+ " sidebar. Add it back to the list and save again. Nothing was changed.");
		assertThat(rowIds("NURSE")).containsExactly(sidebarRow);
	}

	@Test
	void superAdminIs409() throws Exception {
		expectPutRejected(superAdminId().toString(), body("GET /admin/v1/me/menus"), 409, "SYSTEM_ROLE_IMMUTABLE",
				"'SUPER_ADMIN' is a system role and can't be changed or deleted.");
		assertThat(rowIds("SUPER_ADMIN")).hasSize(5);
	}

	@Test
	void superAdminWithAnEmptyListIs409NotA400() throws Exception {
		expectPutRejected(superAdminId().toString(), "{\"permissions\": []}", 409, "SYSTEM_ROLE_IMMUTABLE",
				"'SUPER_ADMIN' is a system role and can't be changed or deleted.");
	}

	@Test
	void unknownRoleIs404OnPut() throws Exception {
		expectPutRejected("00000000-0000-0000-0000-000000000001", body("GET /admin/v1/me/menus"), 404,
				"ROLE_NOT_FOUND", "No role with id 00000000-0000-0000-0000-000000000001.");
	}

	@Test
	void badRowIs400WithItsPosition() throws Exception {
		UUID id = insertRole("NURSE");

		expectPutRejected(id.toString(), body("GET /admin/v1/me/menus", "FOO admin/x"), 400, "VALIDATION_ERROR",
				"Invalid request: permissions[1].httpMethod must be one of GET, POST, PUT, PATCH, DELETE;"
						+ " permissions[1].uriPattern must start with /.");
	}

	@Test
	void missingListOrNullRowIs400() throws Exception {
		UUID id = insertRole("NURSE");

		expectPutRejected(id.toString(), "{}", 400, "VALIDATION_ERROR",
				"Invalid request: permissions must not be null.");
		expectPutRejected(id.toString(), "{\"permissions\": [null]}", 400, "VALIDATION_ERROR",
				"Invalid request: permissions[0] must not be null.");
	}

	// ---- POST /roles/{id}/sync ----

	@Test
	void syncIs204AndWritesNothing() throws Exception {
		UUID id = insertRole("NURSE");
		insertPermission("NURSE", "GET", "/admin/v1/me/menus", null, null);

		syncRole(id.toString())
				.andExpect(status().isNoContent())
				.andExpect(content().string(""));
		sendPendingWrites();

		verify(gatewaySyncClient, times(1)).sync(id);
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
	}

	@Test
	void systemRoleCanBeSynced() throws Exception {
		syncRole(superAdminId().toString()).andExpect(status().isNoContent());

		verify(gatewaySyncClient, times(1)).sync(superAdminId());
	}

	@Test
	void unknownRoleIs404AndNotSynced() throws Exception {
		syncRole("00000000-0000-0000-0000-000000000001")
				.andExpect(status().isNotFound())
				.andExpect(content().json(errorJson("ROLE_NOT_FOUND",
						"No role with id 00000000-0000-0000-0000-000000000001."), JsonCompareMode.STRICT));

		verify(gatewaySyncClient, never()).sync(any(UUID.class));
	}

	@Test
	void failedSyncIs502() throws Exception {
		UUID id = insertRole("NURSE");
		List<String> reasons = new ArrayList<>();
		reasons.add("Gateway reloaded its rules, but Keycloak role sync failed for: NURSE.");
		reasons.add("Gateway sync error: Keycloak is down.");
		reasons.add("Gateway not reachable at http://test-gateway.");
		reasons.add("Gateway did not answer within 10s.");

		for (String reason : reasons) {
			doThrow(new GatewaySyncException(reason)).when(gatewaySyncClient).sync(any(UUID.class));

			syncRole(id.toString())
					.andExpect(status().isBadGateway())
					.andExpect(content().json(errorJson("KEYCLOAK_SYNC_FAILED", "Sync failed. " + reason
							+ " Retry with POST /admin/v1/roles/" + id + "/sync."), JsonCompareMode.STRICT));
		}
		sendPendingWrites();

		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
	}

	// ---- helpers ----

	private ResultActions getPermissions(String roleId) throws Exception {
		return mockMvc.perform(get("/admin/v1/roles/" + roleId + "/permissions")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin")));
	}

	private ResultActions putPermissions(String roleId, String body) throws Exception {
		return mockMvc.perform(put("/admin/v1/roles/" + roleId + "/permissions")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(body));
	}

	private ResultActions syncRole(String roleId) throws Exception {
		return mockMvc.perform(post("/admin/v1/roles/" + roleId + "/sync")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin")));
	}

	/** The given error, no audit row and no gateway call. */
	private void expectPutRejected(String roleId, String body, int status, String code, String message)
			throws Exception {
		putPermissions(roleId, body)
				.andExpect(status().is(status))
				.andExpect(content().json(errorJson(code, message), JsonCompareMode.STRICT));
		sendPendingWrites();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
		verifyNoInteractions(gatewaySyncClient);
	}

	/** A body from "METHOD pattern" pairs, e.g. "GET /admin/v1/me/menus". */
	private String body(String... rows) throws Exception {
		List<Map<String, Object>> permissions = new ArrayList<>();
		for (String row : rows) {
			String[] parts = row.split(" ");
			Map<String, Object> permission = new HashMap<>();
			permission.put("httpMethod", parts[0]);
			permission.put("uriPattern", parts[1]);
			permissions.add(permission);
		}
		return objectMapper.writeValueAsString(Map.of("permissions", permissions));
	}

	/** The ids of a permission set's rows, oldest first. */
	private List<Long> rowIds(String name) {
		return jdbc.queryForList("SELECT id FROM api_permissions WHERE permission_name = ? ORDER BY id", Long.class,
				name);
	}

	private UUID superAdminId() {
		return jdbc.queryForObject("SELECT id FROM roles WHERE name = 'SUPER_ADMIN'", UUID.class);
	}

	private void sendPendingWrites() {
		entityManager.flush();
	}

	/** Inserts one row with the given times and returns its id. */
	private long insertPermissionAt(String name, String method, String pattern, String description,
			Timestamp at) {
		return jdbc.queryForObject("INSERT INTO api_permissions (permission_name, http_method, uri_pattern,"
				+ " description, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?) RETURNING id", Long.class, name,
				method, pattern, description, at, at);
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

	/** Written out and read back, so numbers compare the same way as in a stored row. */
	private JsonNode asJson(Object value) throws Exception {
		return objectMapper.readTree(objectMapper.writeValueAsString(value));
	}

	private String errorJson(String code, String message) throws Exception {
		return objectMapper.writeValueAsString(Map.of("error", Map.of("code", code, "message", message)));
	}
}
