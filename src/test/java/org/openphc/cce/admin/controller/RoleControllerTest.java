package org.openphc.cce.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.audit.AuditAction;
import org.openphc.cce.admin.audit.AuditAssert;
import org.openphc.cce.admin.client.GatewaySyncClient;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.dto.RoleResponse;
import org.openphc.cce.admin.service.RoleCatalog;
import org.openphc.cce.admin.support.KeycloakMenus;
import org.openphc.cce.admin.support.KeycloakRoles;
import org.openphc.cce.admin.support.KeycloakTestContainer;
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
import org.springframework.util.AntPathMatcher;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * /admin/v1/roles called the way a client calls it: a signed token, an ACTIVE local user, roles in a real
 * Keycloak. Keycloak can't roll back, so each test starts by emptying the tables it reads and leaving only
 * SUPER_ADMIN among this service's roles.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class RoleControllerTest {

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
	private ObjectMapper objectMapper;

	// No gateway in tests; each test says what the sync does, and checks whether it was called
	@MockitoBean
	private GatewaySyncClient gatewaySyncClient;

	@Autowired
	private KeycloakClient keycloakClient;

	@Autowired
	private RoleCatalog roleCatalog;

	@BeforeEach
	void startClean() {
		jdbc.update("DELETE FROM audit_log");
		jdbc.update("DELETE FROM user_roles");
		jdbc.update("DELETE FROM users");
		// The SUPER_ADMIN rows come from the seed and stay
		jdbc.update("DELETE FROM api_permissions WHERE permission_name <> 'SUPER_ADMIN'");
		jdbc.update("INSERT INTO users (keycloak_id, username, email, status) VALUES (?, ?, ?, ?)",
				"kc-admin", "admin", "admin@x.com", "ACTIVE");
		KeycloakRoles.resetToSuperAdminOnly(keycloakClient);
		KeycloakMenus.resetToDefaults(keycloakClient);
	}

	// ---- GET /roles ----

	@Test
	void listHasPaginationAndOnlyOurRoles() throws Exception {
		// A permission set of another kind: it has rows in the gateway's table but is not a role
		jdbc.update("INSERT INTO api_permissions (permission_name, http_method, uri_pattern)"
				+ " VALUES ('COLLECTOR_EVENTS_WRITE', 'POST', '/collector/v1/events')");

		getRoles("")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].name").value(contains("SUPER_ADMIN")))
				.andExpect(jsonPath("$.pagination.page").value(1))
				.andExpect(jsonPath("$.pagination.pageSize").value(20))
				.andExpect(jsonPath("$.pagination.total").value(1));
	}

	@Test
	void listIsSortedByName() throws Exception {
		insertRole("ZETA");
		insertRole("ALPHA");
		insertRole("MIDDLE");

		getRoles("")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].name").value(contains("ALPHA", "MIDDLE", "SUPER_ADMIN", "ZETA")))
				.andExpect(jsonPath("$.pagination.total").value(4));
	}

	@Test
	void secondPageHasTheNextRoles() throws Exception {
		insertRole("ZETA");
		insertRole("ALPHA");
		insertRole("MIDDLE");

		getRoles("?page=2&pageSize=2")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].name").value(contains("SUPER_ADMIN", "ZETA")))
				.andExpect(jsonPath("$.pagination.page").value(2))
				.andExpect(jsonPath("$.pagination.pageSize").value(2))
				.andExpect(jsonPath("$.pagination.total").value(4));
	}

	@Test
	void pageSizeOver100Is400() throws Exception {
		getRoles("?pageSize=101")
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
	}

	// ---- GET /roles/{id} ----

	@Test
	void roleHasEveryField() throws Exception {
		UUID superAdminId = superAdminId();

		getRoles("/" + superAdminId)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.id").value(superAdminId.toString()))
				.andExpect(jsonPath("$.data.name").value("SUPER_ADMIN"))
				.andExpect(jsonPath("$.data.displayName").value("Super Admin"))
				.andExpect(jsonPath("$.data.description").value("Full access to the admin API."))
				.andExpect(jsonPath("$.data.isSystem").value(true))
				.andExpect(jsonPath("$.data.createdAt").isNotEmpty())
				.andExpect(jsonPath("$.data.updatedAt").isNotEmpty())
				.andExpect(jsonPath("$.pagination").doesNotExist());
	}

	@Test
	void roleWithoutDescriptionHasNull() throws Exception {
		UUID id = insertRole("ALPHA");

		getRoles("/" + id)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.description").value(nullValue()))
				.andExpect(jsonPath("$.data.isSystem").value(false));
	}

	@Test
	void realmRoleThatIsNotOursIsHiddenAndIs404() throws Exception {
		// e.g. a role the gateway sync made for another permission set: no cceAdmin mark
		KeycloakRole other = keycloakClient.createRealmRole(otherRoleName(), Map.of());

		getRoles("")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].name").value(contains("SUPER_ADMIN")));
		getRoles("/" + other.id())
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error.code").value("ROLE_NOT_FOUND"));
	}

	@Test
	void unknownRoleIs404() throws Exception {
		getRoles("/00000000-0000-0000-0000-000000000001")
				.andExpect(status().isNotFound())
				.andExpect(content().json(errorJson("ROLE_NOT_FOUND",
						"No role with id 00000000-0000-0000-0000-000000000001."), JsonCompareMode.STRICT));
	}

	@Test
	void roleIdThatIsNotAUuidIs400() throws Exception {
		getRoles("/abc")
				.andExpect(status().isBadRequest())
				.andExpect(content().json(errorJson("VALIDATION_ERROR", "Invalid request: id has an invalid value."),
						JsonCompareMode.STRICT));
	}

	// ---- POST /roles: accepted ----

	@Test
	void createIs201WithOnePermissionRowAndOneAuditRow() throws Exception {
		String body = postRole(role("FACILITY_ADMIN"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.name").value("FACILITY_ADMIN"))
				.andExpect(jsonPath("$.data.displayName").value("Facility admin"))
				.andExpect(jsonPath("$.data.description").value("Runs one facility"))
				.andExpect(jsonPath("$.data.isSystem").value(false))
				.andExpect(jsonPath("$.data.createdAt").isNotEmpty())
				.andExpect(jsonPath("$.data.updatedAt").isNotEmpty())
				.andReturn().getResponse().getContentAsString();
		UUID id = UUID.fromString(objectMapper.readTree(body).path("data").path("id").asText());

		List<Map<String, Object>> rows = jdbc.queryForList("SELECT http_method, uri_pattern FROM api_permissions"
				+ " WHERE permission_name = 'FACILITY_ADMIN'");
		assertThat(rows).hasSize(1);
		assertThat(rows.get(0).get("http_method")).isEqualTo("GET");
		assertThat(rows.get(0).get("uri_pattern")).isEqualTo("/admin/v1/me/**");

		AuditAssert.exactlyOneRow(jdbc, AuditAction.ROLE_CREATED, id.toString());
		Map<String, Object> audit = jdbc.queryForMap("SELECT entity_type, before, after -> 'role' ->> 'name' AS role_name,"
				+ " after -> 'role' ->> 'isSystem' AS is_system, after -> 'permissions' -> 0 ->> 'uriPattern' AS uri"
				+ " FROM audit_log WHERE entity_id = ?", id.toString());
		assertThat(audit.get("entity_type")).isEqualTo("ROLE");
		assertThat(audit.get("before")).isNull();
		assertThat(audit.get("role_name")).isEqualTo("FACILITY_ADMIN");
		assertThat(audit.get("is_system")).isEqualTo("false");
		assertThat(audit.get("uri")).isEqualTo("/admin/v1/me/**");

		verify(gatewaySyncClient, times(1)).sync(id);
	}

	@Test
	void defaultRowOpensMeAndMeMenusAtTheGateway() throws Exception {
		postRole(role("FACILITY_ADMIN")).andExpect(status().isCreated());

		String pattern = jdbc.queryForObject("SELECT uri_pattern FROM api_permissions"
				+ " WHERE permission_name = 'FACILITY_ADMIN'", String.class);
		// The gateway matches paths with this same class
		AntPathMatcher gatewayMatcher = new AntPathMatcher();
		assertThat(gatewayMatcher.match(pattern, "/admin/v1/me")).isTrue();
		assertThat(gatewayMatcher.match(pattern, "/admin/v1/me/menus")).isTrue();
	}

	@Test
	void defaultRowPassesThePermissionsCheck() throws Exception {
		String body = postRole(role("FACILITY_ADMIN"))
				.andExpect(status().isCreated())
				.andReturn().getResponse().getContentAsString();
		String id = objectMapper.readTree(body).path("data").path("id").asText();

		// The new role's own list, read and saved back unchanged
		String current = mockMvc.perform(get("/admin/v1/roles/" + id + "/permissions")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin")))
				.andExpect(status().isOk())
				.andReturn().getResponse().getContentAsString();
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("httpMethod", objectMapper.readTree(current).path("data").path(0).path("httpMethod").asText());
		row.put("uriPattern", objectMapper.readTree(current).path("data").path(0).path("uriPattern").asText());

		mockMvc.perform(put("/admin/v1/roles/" + id + "/permissions")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("permissions", List.of(row)))))
				.andExpect(status().isOk());
	}

	@Test
	void isSystemInTheBodyIsIgnored() throws Exception {
		Map<String, Object> body = role("FACILITY_ADMIN");
		body.put("isSystem", true);

		postRole(body)
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.isSystem").value(false));
		assertThat(roleCatalog.findByName("FACILITY_ADMIN").orElseThrow().isSystem()).isFalse();
	}

	@Test
	void blankDescriptionIsStoredAsNone() throws Exception {
		Map<String, Object> body = role("FACILITY_ADMIN");
		body.put("description", "   ");

		postRole(body)
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.description").value(nullValue()));
	}

	// ---- POST /roles: rejected, nothing saved and no sync ----

	@Test
	void lowercaseNameIs400() throws Exception {
		expectCreateRejected(400, role("facility_admin"), "VALIDATION_ERROR",
				"Invalid request: name must be UPPER_SNAKE_CASE, starting with a letter (e.g. FACILITY_ADMIN).");
	}

	@Test
	void missingDisplayNameIs400() throws Exception {
		Map<String, Object> body = role("FACILITY_ADMIN");
		body.remove("displayName");
		expectCreateRejected(400, body, "VALIDATION_ERROR", "Invalid request: displayName must not be blank.");
	}

	@Test
	void blankDisplayNameIs400() throws Exception {
		Map<String, Object> body = role("FACILITY_ADMIN");
		body.put("displayName", "   ");
		expectCreateRejected(400, body, "VALIDATION_ERROR", "Invalid request: displayName must not be blank.");
	}

	@Test
	void tooLongNameIs400() throws Exception {
		expectCreateRejected(400, role("A".repeat(101)), "VALIDATION_ERROR",
				"Invalid request: name size must be between 0 and 100.");
	}

	@Test
	void tooLongDisplayNameIs400() throws Exception {
		Map<String, Object> body = role("FACILITY_ADMIN");
		body.put("displayName", "x".repeat(256));
		expectCreateRejected(400, body, "VALIDATION_ERROR", "Invalid request: displayName size must be between 0 and 255.");
	}

	@Test
	void existingRoleNameIs409() throws Exception {
		expectCreateRejected(409, role("SUPER_ADMIN"), "DUPLICATE_ROLE_NAME",
				"A role named 'SUPER_ADMIN' already exists.");
	}

	@Test
	void nameOfAnotherKeycloakRoleIs409() throws Exception {
		String name = otherRoleName();
		keycloakClient.createRealmRole(name, Map.of());

		expectCreateRejected(409, role(name), "DUPLICATE_ROLE_NAME",
				"Keycloak already has a role named '" + name + "'. Choose another name.");
	}

	@Test
	void nameUsedByAPermissionSetIs409() throws Exception {
		jdbc.update("INSERT INTO api_permissions (permission_name, http_method, uri_pattern)"
				+ " VALUES ('COLLECTOR_EVENTS_WRITE', 'POST', '/collector/v1/events')");

		expectCreateRejected(409, role("COLLECTOR_EVENTS_WRITE"), "DUPLICATE_ROLE_NAME",
				"This name is already used by an existing permission set in the gateway. Choose another name.");
	}

	// ---- PUT /roles/{id}: accepted, never syncs ----

	@Test
	void updateIs200WithBeforeAndAfter() throws Exception {
		UUID id = insertRoleWithDescription("FACILITY_ADMIN", "Facility admin", "Runs one facility");
		Instant updatedAtBefore = updatedAt(id);

		String reply = putRole(id, edit("FACILITY_ADMIN", "Site admin", "Runs one site"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.name").value("FACILITY_ADMIN"))
				.andExpect(jsonPath("$.data.displayName").value("Site admin"))
				.andExpect(jsonPath("$.data.description").value("Runs one site"))
				.andReturn().getResponse().getContentAsString();

		// The reply shows exactly the time that was stored
		String repliedUpdatedAt = objectMapper.readTree(reply).path("data").path("updatedAt").asText();
		assertThat(Instant.parse(repliedUpdatedAt)).isEqualTo(updatedAt(id));

		AuditAssert.exactlyOneRow(jdbc, AuditAction.ROLE_UPDATED, id.toString());
		Map<String, Object> audit = jdbc.queryForMap("SELECT entity_type, before ->> 'displayName' AS before_name,"
				+ " after ->> 'displayName' AS after_name, after ->> 'description' AS after_description"
				+ " FROM audit_log WHERE entity_id = ?", id.toString());
		assertThat(audit.get("entity_type")).isEqualTo("ROLE");
		assertThat(audit.get("before_name")).isEqualTo("Facility admin");
		assertThat(audit.get("after_name")).isEqualTo("Site admin");
		assertThat(audit.get("after_description")).isEqualTo("Runs one site");
		assertThat(updatedAt(id)).isAfter(updatedAtBefore);
		verifyNoInteractions(gatewaySyncClient);
	}

	@Test
	void nameLeftOutIs200() throws Exception {
		UUID id = insertRoleWithDescription("FACILITY_ADMIN", "Facility admin", null);

		putRole(id, edit(null, "Site admin", null))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.displayName").value("Site admin"));
		verifyNoInteractions(gatewaySyncClient);
	}

	@Test
	void sameNameIs200() throws Exception {
		UUID id = insertRoleWithDescription("FACILITY_ADMIN", "Facility admin", null);

		putRole(id, edit("FACILITY_ADMIN", "Site admin", null))
				.andExpect(status().isOk());
		verifyNoInteractions(gatewaySyncClient);
	}

	@Test
	void missingDescriptionClearsIt() throws Exception {
		UUID id = insertRoleWithDescription("FACILITY_ADMIN", "Facility admin", "Runs one facility");

		putRole(id, edit("FACILITY_ADMIN", "Facility admin", null))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.description").value(nullValue()));

		assertThat(roleCatalog.findById(id).orElseThrow().description()).isNull();
		assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'ROLE_UPDATED'")).isEqualTo(1);
	}

	@Test
	void sameValuesWriteNothing() throws Exception {
		UUID id = insertRoleWithDescription("FACILITY_ADMIN", "Facility admin", "Runs one facility");
		Instant updatedAtBefore = updatedAt(id);

		putRole(id, edit("FACILITY_ADMIN", "Facility admin", "Runs one facility"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.displayName").value("Facility admin"));

		assertThat(count("SELECT count(*) FROM audit_log")).isZero();
		assertThat(updatedAt(id)).isEqualTo(updatedAtBefore);
		verifyNoInteractions(gatewaySyncClient);
	}

	// ---- PUT /roles/{id}: rejected, nothing changed ----

	@Test
	void unknownRoleIs404OnPut() throws Exception {
		putRole(UUID.fromString("00000000-0000-0000-0000-000000000001"), edit(null, "Site admin", null))
				.andExpect(status().isNotFound())
				.andExpect(content().json(errorJson("ROLE_NOT_FOUND",
						"No role with id 00000000-0000-0000-0000-000000000001."), JsonCompareMode.STRICT));
	}

	@Test
	void superAdminIs409() throws Exception {
		expectUpdateRejected(superAdminId(), edit(null, "Admins", null), 409, "SYSTEM_ROLE_IMMUTABLE",
				"'SUPER_ADMIN' is a system role and can't be changed or deleted.");
	}

	@Test
	void superAdminRenameIs409NotA400() throws Exception {
		expectUpdateRejected(superAdminId(), edit("ADMIN", "Super Admin", null), 409, "SYSTEM_ROLE_IMMUTABLE",
				"'SUPER_ADMIN' is a system role and can't be changed or deleted.");
	}

	@Test
	void differentNameIs400() throws Exception {
		UUID id = insertRoleWithDescription("FACILITY_ADMIN", "Facility admin", null);
		expectUpdateRejected(id, edit("SITE_ADMIN", "Facility admin", null), 400, "VALIDATION_ERROR",
				"Role name cannot be changed (it is used in Keycloak and the gateway). Only displayName and"
						+ " description can be edited. To use a different name, create a new role. Nothing was changed.");
	}

	@Test
	void missingDisplayNameIs400OnPut() throws Exception {
		UUID id = insertRoleWithDescription("FACILITY_ADMIN", "Facility admin", null);
		expectUpdateRejected(id, edit("FACILITY_ADMIN", null, null), 400, "VALIDATION_ERROR",
				"Invalid request: displayName must not be blank.");
	}

	@Test
	void tooLongDisplayNameIs400OnPut() throws Exception {
		UUID id = insertRoleWithDescription("FACILITY_ADMIN", "Facility admin", null);
		expectUpdateRejected(id, edit("FACILITY_ADMIN", "x".repeat(256), null), 400, "VALIDATION_ERROR",
				"Invalid request: displayName size must be between 0 and 255.");
	}

	// ---- DELETE /roles/{id} ----

	@Test
	void deleteIs204WithEverythingGone() throws Exception {
		UUID id = insertRoleWithDescription("FACILITY_ADMIN", "Facility admin", null);
		linkMenus(id, "dashboard", "compliance");
		jdbc.update("INSERT INTO api_permissions (permission_name, http_method, uri_pattern) VALUES"
				+ " ('FACILITY_ADMIN', 'GET', '/admin/v1/me/menus'), ('FACILITY_ADMIN', 'GET', '/insights/v1/**')");
		// Another permission set that must not be touched
		jdbc.update("INSERT INTO api_permissions (permission_name, http_method, uri_pattern)"
				+ " VALUES ('COLLECTOR_EVENTS_WRITE', 'POST', '/collector/v1/events')");

		mockMvc.perform(delete("/admin/v1/roles/" + id).header("Authorization", "Bearer " + tokens.forUser("kc-admin")))
				.andExpect(status().isNoContent())
				.andExpect(content().string(""));

		// The realm role is gone from Keycloak, its menus with it
		assertThat(keycloakClient.findRealmRoleByName("FACILITY_ADMIN")).isEmpty();
		assertThat(count("SELECT count(*) FROM api_permissions WHERE permission_name = 'FACILITY_ADMIN'")).isZero();
		assertThat(count("SELECT count(*) FROM api_permissions WHERE permission_name = 'COLLECTOR_EVENTS_WRITE'"))
				.isEqualTo(1);
		assertThat(count("SELECT count(*) FROM api_permissions WHERE permission_name = 'SUPER_ADMIN'")).isEqualTo(5);

		AuditAssert.exactlyOneRow(jdbc, AuditAction.ROLE_DELETED, id.toString());
		Map<String, Object> audit = jdbc.queryForMap("SELECT before -> 'role' ->> 'name' AS role_name,"
				+ " before -> 'menus' AS menus, jsonb_array_length(before -> 'permissions') AS permissions, after"
				+ " FROM audit_log WHERE entity_id = ?", id.toString());
		assertThat(audit.get("role_name")).isEqualTo("FACILITY_ADMIN");
		assertThat(objectMapper.readTree(audit.get("menus").toString()).toString())
				.isEqualTo("[\"compliance\",\"dashboard\"]");
		assertThat(audit.get("permissions")).isEqualTo(2);
		assertThat(audit.get("after")).isNull();
		verify(gatewaySyncClient, times(1)).sync(id);
	}

	@Test
	void deleteUnknownRoleIs404() throws Exception {
		mockMvc.perform(delete("/admin/v1/roles/00000000-0000-0000-0000-000000000001")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin")))
				.andExpect(status().isNotFound())
				.andExpect(content().json(errorJson("ROLE_NOT_FOUND",
						"No role with id 00000000-0000-0000-0000-000000000001."), JsonCompareMode.STRICT));
		verifyNoInteractions(gatewaySyncClient);
	}

	@Test
	void deleteSuperAdminIs409() throws Exception {
		expectDeleteRejected(superAdminId(), "SYSTEM_ROLE_IMMUTABLE",
				"'SUPER_ADMIN' is a system role and can't be changed or deleted.");
	}

	@Test
	void deleteRoleHeldByAnInactiveUserIs409() throws Exception {
		UUID id = insertRoleWithDescription("FACILITY_ADMIN", "Facility admin", null);
		linkMenus(id, "dashboard");
		// A disabled Keycloak user still holds the role: an INACTIVE user gets it back when activated
		String raviId = keycloakClient.createUser("ravi-" + UUID.randomUUID().toString().substring(0, 8),
				UUID.randomUUID() + "@x.com", "Ravi", "Kumar");
		keycloakClient.assignRealmRoles(raviId, List.of("FACILITY_ADMIN"));
		keycloakClient.setEnabled(raviId, false);

		try {
			expectDeleteRejected(id, "ROLE_IN_USE", "'FACILITY_ADMIN' is still held by at least one user (active or"
					+ " not). Remove it from those users first. Nothing was deleted.");
			// Nothing was deleted: the role keeps its menus
			assertThat(keycloakClient.listCompositeClientRoleIds(id.toString()))
					.containsExactly(KeycloakMenus.find(keycloakClient, "dashboard").id());
		} finally {
			keycloakClient.deleteUser(raviId);
		}
	}

	// ---- helpers ----

	private ResultActions getRoles(String rest) throws Exception {
		return mockMvc.perform(get("/admin/v1/roles" + rest).header("Authorization", "Bearer " + tokens.forUser("kc-admin")));
	}

	/** The given 409; the role is still there, no audit row, no sync. */
	private void expectDeleteRejected(UUID id, String code, String message) throws Exception {
		mockMvc.perform(delete("/admin/v1/roles/" + id).header("Authorization", "Bearer " + tokens.forUser("kc-admin")))
				.andExpect(status().isConflict())
				.andExpect(content().json(errorJson(code, message), JsonCompareMode.STRICT));

		assertThat(roleCatalog.findById(id)).isPresent();
		assertThat(count("SELECT count(*) FROM audit_log")).isZero();
		verifyNoInteractions(gatewaySyncClient);
	}

	/** Puts these default menus inside the role's realm role. */
	private void linkMenus(UUID roleId, String... menuKeys) {
		List<String> ids = new ArrayList<>();
		for (String key : menuKeys) {
			ids.add(KeycloakMenus.find(keycloakClient, key).id());
		}
		keycloakClient.addComposites(roleId.toString(), ids);
	}

	private ResultActions putRole(UUID id, Map<String, Object> body) throws Exception {
		return mockMvc.perform(put("/admin/v1/roles/" + id)
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(body)));
	}

	/** The given error; the role is unchanged in Keycloak, no audit row, no sync. */
	private void expectUpdateRejected(UUID id, Map<String, Object> body, int status, String code, String message)
			throws Exception {
		RoleResponse before = roleCatalog.findById(id).orElseThrow();

		putRole(id, body)
				.andExpect(status().is(status))
				.andExpect(content().json(errorJson(code, message), JsonCompareMode.STRICT));

		assertThat(roleCatalog.findById(id)).contains(before);
		assertThat(count("SELECT count(*) FROM audit_log")).isZero();
		verifyNoInteractions(gatewaySyncClient);
	}

	/** A PUT body; a null name or description is left out. */
	private Map<String, Object> edit(String name, String displayName, String description) {
		Map<String, Object> body = new LinkedHashMap<>();
		if (name != null) {
			body.put("name", name);
		}
		body.put("displayName", displayName);
		if (description != null) {
			body.put("description", description);
		}
		return body;
	}

	private UUID insertRoleWithDescription(String name, String displayName, String description) {
		return KeycloakRoles.create(keycloakClient, name, displayName, description);
	}

	private UUID superAdminId() {
		return KeycloakRoles.id(keycloakClient, "SUPER_ADMIN");
	}

	private Instant updatedAt(UUID id) {
		return roleCatalog.findById(id).orElseThrow().updatedAt();
	}

	private ResultActions postRole(Map<String, Object> body) throws Exception {
		return mockMvc.perform(post("/admin/v1/roles")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(body)));
	}

	/** The given error, and nothing saved: still only SUPER_ADMIN, its rows, no audit row, no sync. */
	private void expectCreateRejected(int status, Map<String, Object> body, String code, String message)
			throws Exception {
		int permissionsBefore = count("SELECT count(*) FROM api_permissions");

		postRole(body)
				.andExpect(status().is(status))
				.andExpect(content().json(errorJson(code, message), JsonCompareMode.STRICT));

		assertThat(roleCatalog.all()).extracting(RoleResponse::name).containsExactly("SUPER_ADMIN");
		assertThat(count("SELECT count(*) FROM api_permissions")).isEqualTo(permissionsBefore);
		assertThat(count("SELECT count(*) FROM audit_log")).isZero();
		verifyNoInteractions(gatewaySyncClient);
	}

	/** A valid create body; tests change or remove fields from it. */
	private Map<String, Object> role(String name) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("name", name);
		body.put("displayName", "Facility admin");
		body.put("description", "Runs one facility");
		return body;
	}

	private int count(String sql) {
		return jdbc.queryForObject(sql, Integer.class);
	}

	/** A realm role name no other test uses; Keycloak keeps realm roles between tests. */
	private String otherRoleName() {
		return "OTHER_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
	}

	private UUID insertRole(String name) {
		return KeycloakRoles.create(keycloakClient, name, name, null);
	}

	private String errorJson(String code, String message) throws Exception {
		return objectMapper.writeValueAsString(Map.of("error", Map.of("code", code, "message", message)));
	}
}
