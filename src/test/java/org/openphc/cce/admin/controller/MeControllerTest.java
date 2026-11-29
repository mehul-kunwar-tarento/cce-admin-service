package org.openphc.cce.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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

		linkMenu(roleId("NURSE"), "dashboard");

		getMe("kc-alice").andExpect(status().isOk());
		getMenus("kc-alice").andExpect(status().isOk()).andExpect(jsonPath("$.data[*].key").value(contains("dashboard")));

		entityManager.flush();
		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
		verifyNoInteractions(keycloakClient, gatewaySyncClient);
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
	void roleChangeShowsOnTheSameToken() throws Exception {
		UUID aliceId = insertUser("kc-alice", "alice", null);
		insertUser("kc-admin", "admin", null);
		UUID doctor = insertRole("DOCTOR");
		UUID nurse = insertRole("NURSE");
		linkMenu(doctor, "dashboard");
		linkMenu(nurse, "exports");
		giveRole(aliceId, doctor);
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

	private UUID insertRole(String name) {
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
		return jdbc.queryForObject("SELECT id FROM menus WHERE key = ?", UUID.class, key);
	}

	private void linkMenu(UUID roleId, String menuKey) {
		jdbc.update("INSERT INTO role_menus (role_id, menu_id) SELECT ?, id FROM menus WHERE key = ?", roleId, menuKey);
	}

	private void insertNav(String key, int sortOrder) {
		jdbc.update("INSERT INTO menus (key, label, path, type, sort_order) VALUES (?, ?, ?, 'NAV', ?)",
				key, key, "/" + key, sortOrder);
	}

	private void insertDetail(String key, String parentKey, int sortOrder) {
		jdbc.update("INSERT INTO menus (key, label, path, type, parent_id, sort_order)"
				+ " SELECT ?, ?, ?, 'DETAIL', id, ? FROM menus WHERE key = ?",
				key, key, "/" + key + "/:id", sortOrder, parentKey);
	}

	private void deactivate(String menuKey) {
		jdbc.update("UPDATE menus SET is_active = false WHERE key = ?", menuKey);
	}
}
