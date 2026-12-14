package org.openphc.cce.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.audit.AuditAction;
import org.openphc.cce.admin.audit.AuditAssert;
import org.openphc.cce.admin.client.GatewaySyncClient;
import org.openphc.cce.admin.bootstrap.MenuSeedRunner;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.security.TestTokens;
import org.openphc.cce.admin.support.KeycloakMenus;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * /admin/v1/roles/{id}/menus called the way a client calls it: a signed token, an ACTIVE local user, menus and
 * realm roles in a real Keycloak. Keycloak can't roll back, and audit rows are written in a transaction of their
 * own, so each test starts by emptying the tables it reads and putting the 12 default menus back.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class RoleMenuControllerTest {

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

	// No gateway in tests; role menus must never call it
	@MockitoBean
	private GatewaySyncClient gatewaySyncClient;

	// The real client, watched, so a test can check that only the difference is written
	@MockitoSpyBean
	private KeycloakClient keycloakClient;

	@BeforeEach
	void startClean() {
		jdbc.update("DELETE FROM audit_log");
		jdbc.update("DELETE FROM role_menus");
		jdbc.update("DELETE FROM user_roles");
		jdbc.update("DELETE FROM users");
		// SUPER_ADMIN comes from the seed and stays
		jdbc.update("DELETE FROM roles WHERE is_system = false");
		jdbc.update("INSERT INTO users (keycloak_id, username, email, status) VALUES (?, ?, ?, ?)",
				"kc-admin", "admin", "admin@x.com", "ACTIVE");
		KeycloakMenus.resetToDefaults(keycloakClient);
	}

	// ---- GET /roles/{id}/menus ----

	@Test
	void menusAreInSidebarOrder() throws Exception {
		UUID id = insertRole("NURSE");
		linkMenu(id, "exports");
		linkMenu(id, "patient-detail");
		linkMenu(id, "dashboard");
		linkMenu(id, "patients");
		linkMenu(id, "compliance");

		getMenus(id.toString())
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(
						contains("dashboard", "compliance", "patients", "patient-detail", "exports")));
	}

	@Test
	void sameSortOrderIsOrderedByKey() throws Exception {
		insertNav("zz-b", 500);
		insertNav("zz-a", 500);
		UUID id = insertRole("NURSE");
		linkMenu(id, "zz-b");
		linkMenu(id, "zz-a");

		getMenus(id.toString())
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("zz-a", "zz-b")));
	}

	@Test
	void itemHasEveryField() throws Exception {
		UUID id = insertRole("NURSE");
		linkMenu(id, "patient-detail");
		UUID menuId = menuId("patient-detail");
		UUID parentId = menuId("patients");

		getMenus(id.toString())
				.andExpect(status().isOk())
				.andExpect(content().json(objectMapper.writeValueAsString(Map.of("data", List.of(Map.of(
						"id", menuId.toString(),
						"key", "patient-detail",
						"label", "Patient detail",
						"type", "DETAIL",
						"parentId", parentId.toString())))), JsonCompareMode.STRICT));
	}

	@Test
	void roleWithoutMenusHasEmptyList() throws Exception {
		UUID superAdminId = jdbc.queryForObject("SELECT id FROM roles WHERE name = 'SUPER_ADMIN'", UUID.class);

		getMenus(superAdminId.toString())
				.andExpect(status().isOk())
				.andExpect(content().json("{\"data\": []}", JsonCompareMode.STRICT));
	}

	@Test
	void unknownRoleIs404() throws Exception {
		getMenus("00000000-0000-0000-0000-000000000001")
				.andExpect(status().isNotFound())
				.andExpect(content().json(errorJson("ROLE_NOT_FOUND",
						"No role with id 00000000-0000-0000-0000-000000000001."), JsonCompareMode.STRICT));
	}

	@Test
	void roleIdThatIsNotAUuidIs400() throws Exception {
		getMenus("abc")
				.andExpect(status().isBadRequest())
				.andExpect(content().json(errorJson("VALIDATION_ERROR", "Invalid request: id has an invalid value."),
						JsonCompareMode.STRICT));
	}

	// ---- PUT /roles/{id}/menus: saved ----

	@Test
	void replaceChangesOnlyTheDifference() throws Exception {
		UUID id = insertRole("NURSE");
		linkMenu(id, "dashboard");
		linkMenu(id, "exports");

		putMenus(id.toString(), menuIdsBody("dashboard", "compliance"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.menus[*].key").value(contains("dashboard", "compliance")))
				.andExpect(content().json("{\"data\": {\"warnings\": []}}"));

		assertLinks(id, "compliance", "dashboard");
		// Only the difference went to Keycloak: dashboard was neither taken out nor put back. The ids are read
		// before verify(), since reading them calls the watched client too
		String realmRoleId = realmRoleId(id);
		List<String> compliance = List.of(menuId("compliance").toString());
		List<String> exports = List.of(menuId("exports").toString());
		verify(keycloakClient).addComposites(realmRoleId, compliance);
		verify(keycloakClient).removeComposites(realmRoleId, exports);
		AuditAssert.exactlyOneRow(jdbc, AuditAction.ROLE_MENUS_UPDATED, id.toString());
		Map<String, Object> audit = jdbc.queryForMap("SELECT entity_type, before::text AS before,"
				+ " after::text AS after FROM audit_log WHERE entity_id = ?", id.toString());
		assertThat(audit.get("entity_type")).isEqualTo("ROLE");
		assertThat(objectMapper.readTree((String) audit.get("before")))
				.isEqualTo(objectMapper.readTree("{\"menus\": [\"dashboard\", \"exports\"]}"));
		assertThat(objectMapper.readTree((String) audit.get("after")))
				.isEqualTo(objectMapper.readTree("{\"menus\": [\"compliance\", \"dashboard\"]}"));
	}

	@Test
	void detailWithoutItsParentIsSavedWithAWarning() throws Exception {
		UUID id = insertRole("NURSE");

		putMenus(id.toString(), menuIdsBody("patient-detail"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.menus[*].key").value(contains("patient-detail")))
				.andExpect(jsonPath("$.data.warnings").value(contains("DETAIL 'patient-detail' given without its"
						+ " parent 'patients'; users get it only if another of their roles gives 'patients'.")));

		assertLinks(id, "patient-detail");
	}

	@Test
	void detailWithItsParentHasNoWarning() throws Exception {
		UUID id = insertRole("NURSE");

		putMenus(id.toString(), menuIdsBody("patients", "patient-detail"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.menus[*].key").value(contains("patients", "patient-detail")))
				.andExpect(content().json("{\"data\": {\"warnings\": []}}"));
	}

	@Test
	void emptyListRemovesEveryMenu() throws Exception {
		UUID id = insertRole("NURSE");
		linkMenu(id, "dashboard");
		linkMenu(id, "exports");

		putMenus(id.toString(), "{\"menuIds\": []}")
				.andExpect(status().isOk())
				.andExpect(content().json("{\"data\": {\"menus\": [], \"warnings\": []}}", JsonCompareMode.STRICT));

		assertLinks(id);
		String after = jdbc.queryForObject("SELECT after::text FROM audit_log WHERE entity_id = ?", String.class,
				id.toString());
		assertThat(objectMapper.readTree(after)).isEqualTo(objectMapper.readTree("{\"menus\": []}"));
	}

	@Test
	void duplicateIdsAreSavedOnce() throws Exception {
		UUID id = insertRole("NURSE");

		putMenus(id.toString(), menuIdsBody("dashboard", "dashboard"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.menus[*].key").value(contains("dashboard")));

		assertLinks(id, "dashboard");
	}

	@Test
	void sameSetWritesNothing() throws Exception {
		UUID id = insertRole("NURSE");
		linkMenu(id, "dashboard");
		linkMenu(id, "patient-detail");

		// The same set in another order, with one id twice
		putMenus(id.toString(), menuIdsBody("patient-detail", "dashboard", "patient-detail"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.menus[*].key").value(contains("dashboard", "patient-detail")))
				.andExpect(jsonPath("$.data.warnings.length()").value(1));

		assertLinks(id, "dashboard", "patient-detail");
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
	}

	@Test
	void inactiveMenuCanBeAssigned() throws Exception {
		KeycloakMenus.setAttribute(keycloakClient, "events", "isActive", "false");
		UUID id = insertRole("NURSE");

		putMenus(id.toString(), menuIdsBody("events"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.menus[*].key").value(contains("events")));

		assertLinks(id, "events");
	}

	@Test
	void noGatewayCall() throws Exception {
		UUID id = insertRole("NURSE");
		linkMenu(id, "exports");

		getMenus(id.toString()).andExpect(status().isOk());
		putMenus(id.toString(), menuIdsBody("dashboard", "patient-detail")).andExpect(status().isOk());
		putMenus(id.toString(), menuIdsBody("dashboard", "patient-detail")).andExpect(status().isOk());

		verifyNoInteractions(gatewaySyncClient);
	}

	// ---- PUT /roles/{id}/menus: rejected ----

	@Test
	void missingMenuIdsIs400() throws Exception {
		UUID id = insertRole("NURSE");
		linkMenu(id, "dashboard");

		expectPutRejected(id.toString(), "{}", 400, "VALIDATION_ERROR", "Invalid request: menuIds must not be null.");
		assertLinks(id, "dashboard");
	}

	@Test
	void nullInsideTheListIs400() throws Exception {
		UUID id = insertRole("NURSE");
		linkMenu(id, "dashboard");
		String body = objectMapper.writeValueAsString(
				Map.of("menuIds", Arrays.asList(menuId("dashboard").toString(), null)));

		expectPutRejected(id.toString(), body, 400, "VALIDATION_ERROR",
				"Invalid request: menuIds[1] must not be null.");
		assertLinks(id, "dashboard");
	}

	@Test
	void unknownRoleIs404OnPut() throws Exception {
		expectPutRejected("00000000-0000-0000-0000-000000000001", menuIdsBody("dashboard"), 404, "ROLE_NOT_FOUND",
				"No role with id 00000000-0000-0000-0000-000000000001.");
	}

	@Test
	void superAdminIs409() throws Exception {
		UUID id = superAdminId();

		expectPutRejected(id.toString(), menuIdsBody("dashboard"), 409, "SYSTEM_ROLE_IMMUTABLE",
				"'SUPER_ADMIN' is a system role and can't be changed or deleted.");
		assertLinks(id);
	}

	@Test
	void superAdminWithAnUnknownIdIs409NotA400() throws Exception {
		UUID id = superAdminId();
		String body = objectMapper.writeValueAsString(
				Map.of("menuIds", List.of("00000000-0000-0000-0000-000000000001")));

		expectPutRejected(id.toString(), body, 409, "SYSTEM_ROLE_IMMUTABLE",
				"'SUPER_ADMIN' is a system role and can't be changed or deleted.");
	}

	@Test
	void unknownMenuIdsAreNamed() throws Exception {
		UUID id = insertRole("NURSE");
		linkMenu(id, "dashboard");
		// One of them twice, and four that a HashSet gives back out of text order: the message names each
		// once, sorted as text
		String body = objectMapper.writeValueAsString(Map.of("menuIds", List.of(
				"ffffffff-0000-0000-0000-000000000002",
				menuId("compliance").toString(),
				"aaaaaaaa-0000-0000-0000-000000000004",
				"00000000-0000-0000-0000-000000000001",
				"11111111-0000-0000-0000-000000000003",
				"ffffffff-0000-0000-0000-000000000002")));

		expectPutRejected(id.toString(), body, 400, "VALIDATION_ERROR", "Unknown menu id(s):"
				+ " 00000000-0000-0000-0000-000000000001, 11111111-0000-0000-0000-000000000003,"
				+ " aaaaaaaa-0000-0000-0000-000000000004, ffffffff-0000-0000-0000-000000000002. Nothing was changed.");
		assertLinks(id, "dashboard");
	}

	@Test
	void menuIdThatIsNotAUuidIs400() throws Exception {
		UUID id = insertRole("NURSE");

		expectPutRejected(id.toString(), "{\"menuIds\": [\"abc\"]}", 400, "VALIDATION_ERROR",
				"Request body is not valid JSON, or a field has the wrong type.");
	}

	@Test
	void roleIdThatIsNotAUuidIs400OnPut() throws Exception {
		expectPutRejected("abc", menuIdsBody("dashboard"), 400, "VALIDATION_ERROR",
				"Invalid request: id has an invalid value.");
	}

	// ---- role not in Keycloak yet ----

	@Test
	void roleNotInKeycloakYetHasNoMenus() throws Exception {
		UUID id = insertRoleOnlyInOurTable("ROLE_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());

		getMenus(id.toString())
				.andExpect(status().isOk())
				.andExpect(content().json("{\"data\": []}", JsonCompareMode.STRICT));
	}

	@Test
	void roleNotInKeycloakYetCantTakeMenus() throws Exception {
		UUID id = insertRoleOnlyInOurTable("ROLE_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());

		expectPutRejected(id.toString(), menuIdsBody("dashboard"), 502, "KEYCLOAK_SYNC_FAILED",
				"Role not in Keycloak yet. Retry POST /admin/v1/roles/" + id + "/sync, then save the menus again."
						+ " Nothing was changed.");
		verify(keycloakClient, never()).addComposites(anyString(), anyList());
	}

	// ---- helpers ----

	private ResultActions getMenus(String roleId) throws Exception {
		return mockMvc.perform(get("/admin/v1/roles/" + roleId + "/menus")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin")));
	}

	private ResultActions putMenus(String roleId, String body) throws Exception {
		return mockMvc.perform(put("/admin/v1/roles/" + roleId + "/menus")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(body));
	}

	/** The given error, and no audit row. */
	private void expectPutRejected(String roleId, String body, int status, String code, String message)
			throws Exception {
		putMenus(roleId, body)
				.andExpect(status().is(status))
				.andExpect(content().json(errorJson(code, message), JsonCompareMode.STRICT));
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
	}

	/** The role's realm role in Keycloak has exactly these menus. */
	private void assertLinks(UUID roleId, String... keys) {
		List<String> expected = new ArrayList<>();
		for (String key : keys) {
			expected.add(menuId(key).toString());
		}
		assertThat(keycloakClient.listCompositeClientRoleIds(realmRoleId(roleId)))
				.containsExactlyInAnyOrderElementsOf(expected);
	}

	private String menuIdsBody(String... keys) throws Exception {
		List<String> ids = new ArrayList<>();
		for (String key : keys) {
			ids.add(menuId(key).toString());
		}
		return objectMapper.writeValueAsString(Map.of("menuIds", ids));
	}

	private UUID superAdminId() {
		return jdbc.queryForObject("SELECT id FROM roles WHERE name = 'SUPER_ADMIN'", UUID.class);
	}

	/**
	 * A role in our table and its realm role in Keycloak, as gateway sync leaves them. Keycloak keeps realm roles
	 * between tests, so the name gets a part of its own.
	 */
	private UUID insertRole(String name) {
		String uniqueName = name + "_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
		keycloakClient.createRealmRole(uniqueName, Map.of());
		return insertRoleOnlyInOurTable(uniqueName);
	}

	/** A role whose gateway sync hasn't worked yet: no realm role in Keycloak. */
	private UUID insertRoleOnlyInOurTable(String name) {
		return jdbc.queryForObject("INSERT INTO roles (name, display_name) VALUES (?, ?) RETURNING id",
				UUID.class, name, name);
	}

	private String realmRoleId(UUID roleId) {
		String name = jdbc.queryForObject("SELECT name FROM roles WHERE id = ?", String.class, roleId);
		return keycloakClient.findRealmRoleByName(name).orElseThrow().id();
	}

	private void insertNav(String key, int sortOrder) {
		keycloakClient.createClientRole(MenuSeedRunner.MENU_PREFIX + key, Map.of("label", key, "path", "/" + key,
				"type", "NAV", "sortOrder", String.valueOf(sortOrder), "isActive", "true"));
	}

	private void linkMenu(UUID roleId, String menuKey) {
		keycloakClient.addComposites(realmRoleId(roleId), List.of(menuId(menuKey).toString()));
	}

	private UUID menuId(String key) {
		return UUID.fromString(KeycloakMenus.find(keycloakClient, key).id());
	}

	private String errorJson(String code, String message) throws Exception {
		return objectMapper.writeValueAsString(Map.of("error", Map.of("code", code, "message", message)));
	}
}
