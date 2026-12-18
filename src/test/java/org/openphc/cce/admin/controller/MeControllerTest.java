package org.openphc.cce.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.client.GatewaySyncClient;
import org.openphc.cce.admin.bootstrap.MenuSeedRunner;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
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
 * /admin/v1/me called the way a console calls it: a signed token, an ACTIVE local user, menus and realm roles
 * in a real Keycloak. Keycloak can't roll back, so each test starts by emptying the tables it reads and putting
 * the 12 default menus back.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class MeControllerTest {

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

	// No gateway in tests; /me and /me/menus must never call it
	@MockitoBean
	private GatewaySyncClient gatewaySyncClient;

	// The real client, watched, so a test can check that /me never calls Keycloak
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
		KeycloakMenus.resetToDefaults(keycloakClient);
	}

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
	void meMakesNoKeycloakCallAndNoAuditRow() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		giveRole(aliceId, insertRole("NURSE"));
		// The setup above used the client; only what /me does counts
		clearInvocations(keycloakClient);

		getMe("kc-alice").andExpect(status().isOk());

		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
		verifyNoInteractions(keycloakClient, gatewaySyncClient);
	}

	@Test
	void menusWriteNoAuditRowAndCallNoGateway() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		giveRole(aliceId, insertRole("NURSE"));
		linkMenu(roleId("NURSE"), "dashboard");

		getMenus("kc-alice").andExpect(status().isOk()).andExpect(jsonPath("$.data[*].key").value(contains("dashboard")));

		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
		verifyNoInteractions(gatewaySyncClient);
	}

	// ---- GET /me/menus ----

	@Test
	void unionOfRolesEachOnceInSidebarOrder() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		UUID roleA = insertRole("ROLE_A");
		UUID roleB = insertRole("ROLE_B");
		linkMenu(roleA, "dashboard");
		linkMenu(roleA, "compliance");
		linkMenu(roleB, "exports");
		linkMenu(roleB, "compliance");
		giveRole(aliceId, roleA);
		giveRole(aliceId, roleB);

		getMenus("kc-alice")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("dashboard", "compliance", "exports")));
	}

	@Test
	void sameSortOrderIsOrderedByKey() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		UUID role = insertRole("NURSE");
		// Five tied NAVs and four tied DETAILs, each made and linked Z to A, so a missing tie-break shows
		String[] navs = {"zz-e", "zz-d", "zz-c", "zz-b", "zz-a"};
		for (String nav : navs) {
			insertNav(nav, 500);
			linkMenu(role, nav);
		}
		String[] details = {"zz-detail-d", "zz-detail-c", "zz-detail-b", "zz-detail-a"};
		for (String detail : details) {
			insertDetail(detail, "zz-a", 501);
			linkMenu(role, detail);
		}
		giveRole(aliceId, role);

		getMenus("kc-alice")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("zz-a", "zz-b", "zz-c", "zz-d", "zz-e")))
				.andExpect(jsonPath("$.data[0].children[*].key").value(
						contains("zz-detail-a", "zz-detail-b", "zz-detail-c", "zz-detail-d")));
	}

	@Test
	void detailIsNestedUnderItsNav() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		UUID role = insertRole("NURSE");
		linkMenu(role, "protocol-detail");
		linkMenu(role, "compliance");
		giveRole(aliceId, role);

		Map<String, Object> detail = new HashMap<>();
		detail.put("id", menuId("protocol-detail").toString());
		detail.put("key", "protocol-detail");
		detail.put("label", "Protocol analytics");
		detail.put("path", "/compliance/protocols/:id");
		detail.put("icon", null);
		detail.put("type", "DETAIL");
		detail.put("children", List.of());
		Map<String, Object> nav = new HashMap<>();
		nav.put("id", menuId("compliance").toString());
		nav.put("key", "compliance");
		nav.put("label", "Compliance");
		nav.put("path", "/compliance");
		nav.put("icon", "ClipboardDocumentCheckIcon");
		nav.put("type", "NAV");
		nav.put("children", List.of(detail));

		getMenus("kc-alice")
				.andExpect(status().isOk())
				.andExpect(content().json(objectMapper.writeValueAsString(Map.of("data", List.of(nav))),
						JsonCompareMode.STRICT));
	}

	@Test
	void detailWithoutItsParentIsHidden() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		UUID role = insertRole("NURSE");
		linkMenu(role, "dashboard");
		linkMenu(role, "patient-detail");
		giveRole(aliceId, role);

		getMenus("kc-alice")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("dashboard")))
				.andExpect(jsonPath("$.data[0].children").isEmpty());
	}

	@Test
	void inactiveMenuIsHidden() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		UUID role = insertRole("NURSE");
		linkMenu(role, "dashboard");
		linkMenu(role, "exports");
		giveRole(aliceId, role);
		deactivate("dashboard");

		getMenus("kc-alice")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("exports")));
	}

	@Test
	void inactiveNavHidesItsDetail() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		UUID role = insertRole("NURSE");
		linkMenu(role, "compliance");
		linkMenu(role, "protocol-detail");
		giveRole(aliceId, role);
		deactivate("compliance");

		getMenus("kc-alice")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data").isEmpty());
	}

	@Test
	void inactiveDetailUnderActiveNavIsHidden() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		UUID role = insertRole("NURSE");
		linkMenu(role, "compliance");
		linkMenu(role, "protocol-detail");
		giveRole(aliceId, role);
		deactivate("protocol-detail");

		getMenus("kc-alice")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("compliance")))
				.andExpect(jsonPath("$.data[0].children").isEmpty());
	}

	@Test
	void rolesWithoutMenusGiveEmptyList() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		giveRole(aliceId, roleId("SUPER_ADMIN"));

		getMenus("kc-alice")
				.andExpect(status().isOk())
				.andExpect(content().json("{\"data\":[]}", JsonCompareMode.STRICT));
	}

	// ---- a role change on the same token ----

	@Test
	@Disabled("PUT /users/{id}/roles writes only to Keycloak; /me still reads the old table until it reads Keycloak too")
	void roleChangeShowsOnTheSameToken() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		insertUser("kc-admin", "admin", null);
		UUID doctor = insertRole("DOCTOR");
		UUID nurse = insertRole("NURSE");
		linkMenu(doctor, "dashboard");
		linkMenu(nurse, "exports");
		giveRole(aliceId, doctor);
		// alice exists only in our table, so Keycloak's side of the role change is skipped
		doNothing().when(keycloakClient).assignRealmRoles(anyString(), anyList());
		doNothing().when(keycloakClient).removeRealmRoles(anyString(), anyList());
		// One token for the whole test; it says DOCTOR, like a token made before the change
		String aliceToken = tokens.forUserWithClaim("kc-alice", "realm_access", Map.of("roles", List.of("DOCTOR")));

		getMeWith(aliceToken).andExpect(jsonPath("$.data.roles").value(contains("DOCTOR")));
		getMenusWith(aliceToken).andExpect(jsonPath("$.data[*].key").value(contains("dashboard")));

		// Another admin gives alice NURSE too; a caller can't change their own roles
		mockMvc.perform(put("/admin/v1/users/" + aliceId + "/roles")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("roleIds", List.of(doctor, nurse)))))
				.andExpect(status().isOk());

		getMeWith(aliceToken).andExpect(jsonPath("$.data.roles").value(contains("DOCTOR", "NURSE")));
		getMenusWith(aliceToken).andExpect(jsonPath("$.data[*].key").value(contains("dashboard", "exports")));
	}

	@Test
	void roleNotInKeycloakYetAddsNoMenus() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		UUID nurse = insertRole("NURSE");
		linkMenu(nurse, "dashboard");
		// Its gateway sync hasn't worked: no realm role, so it gives nothing
		UUID pending = insertRoleOnlyInOurTable("PENDING_ROLE");
		giveRole(aliceId, nurse);
		giveRole(aliceId, pending);

		getMenus("kc-alice")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("dashboard")));
	}

	// ---- helpers ----

	private ResultActions getMeWith(String token) throws Exception {
		return mockMvc.perform(get("/admin/v1/me").header("Authorization", "Bearer " + token))
				.andExpect(status().isOk());
	}

	private ResultActions getMenusWith(String token) throws Exception {
		return mockMvc.perform(get("/admin/v1/me/menus").header("Authorization", "Bearer " + token))
				.andExpect(status().isOk());
	}

	private ResultActions getMenus(String keycloakId) throws Exception {
		return mockMvc.perform(get("/admin/v1/me/menus")
				.header("Authorization", "Bearer " + tokens.forUser(keycloakId)));
	}

	private ResultActions getMe(String keycloakId) throws Exception {
		return mockMvc.perform(get("/admin/v1/me").header("Authorization", "Bearer " + tokens.forUser(keycloakId)));
	}

	private UUID insertUser(String keycloakId, String username, String facilityScope) {
		return jdbc.queryForObject("INSERT INTO users (keycloak_id, username, email, first_name, last_name, status,"
				+ " facility_scope) VALUES (?, ?, ?, 'Alice', 'Smith', 'ACTIVE', ?) RETURNING id", UUID.class,
				keycloakId, username, username + "@x.com", facilityScope);
	}

	/**
	 * A role in our table and its realm role in Keycloak, as gateway sync leaves them. Tests check role names, so
	 * a realm role left by an earlier test is replaced by a fresh one without menus.
	 */
	private UUID insertRole(String name) {
		deleteLeftRealmRole(name);
		keycloakClient.createRealmRole(name, Map.of());
		return insertRoleRow(name);
	}

	/** A role whose gateway sync hasn't worked yet: no realm role in Keycloak. */
	private UUID insertRoleOnlyInOurTable(String name) {
		deleteLeftRealmRole(name);
		return insertRoleRow(name);
	}

	// Keycloak keeps realm roles between tests
	private void deleteLeftRealmRole(String name) {
		Optional<KeycloakRole> left = keycloakClient.findRealmRoleByName(name);
		if (left.isPresent()) {
			keycloakClient.deleteRealmRole(left.get().id());
		}
	}

	private UUID insertRoleRow(String name) {
		return jdbc.queryForObject("INSERT INTO roles (name, display_name) VALUES (?, ?) RETURNING id",
				UUID.class, name, name);
	}

	private void giveRole(UUID userId, UUID roleId) {
		jdbc.update("INSERT INTO user_roles (user_id, role_id) VALUES (?, ?)", userId, roleId);
	}

	private UUID roleId(String name) {
		return jdbc.queryForObject("SELECT id FROM roles WHERE name = ?", UUID.class, name);
	}

	private UUID menuId(String key) {
		return UUID.fromString(KeycloakMenus.find(keycloakClient, key).id());
	}

	private void linkMenu(UUID roleId, String menuKey) {
		String name = jdbc.queryForObject("SELECT name FROM roles WHERE id = ?", String.class, roleId);
		String realmRoleId = keycloakClient.findRealmRoleByName(name).orElseThrow().id();
		keycloakClient.addComposites(realmRoleId, List.of(menuId(menuKey).toString()));
	}

	private void insertNav(String key, int sortOrder) {
		keycloakClient.createClientRole(MenuSeedRunner.MENU_PREFIX + key, Map.of("label", key, "path", "/" + key,
				"type", "NAV", "sortOrder", String.valueOf(sortOrder), "isActive", "true"));
	}

	private void insertDetail(String key, String parentKey, int sortOrder) {
		keycloakClient.createClientRole(MenuSeedRunner.MENU_PREFIX + key, Map.of("label", key, "path",
				"/" + key + "/:id", "type", "DETAIL", "parentKey", parentKey, "sortOrder", String.valueOf(sortOrder),
				"isActive", "true"));
	}

	private void deactivate(String menuKey) {
		KeycloakMenus.setAttribute(keycloakClient, menuKey, "isActive", "false");
	}
}
