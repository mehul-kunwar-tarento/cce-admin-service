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
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.client.GatewaySyncClient;
import org.openphc.cce.admin.bootstrap.MenuSeedRunner;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.security.TestTokens;
import org.openphc.cce.admin.support.KeycloakMenus;
import org.openphc.cce.admin.support.KeycloakRoles;
import org.openphc.cce.admin.support.KeycloakTestContainer;
import org.openphc.cce.admin.support.KeycloakUsers;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * /admin/v1/me called the way a console calls it: a signed token, an ACTIVE local user whose Keycloak id is a
 * real Keycloak user, and that user's roles and menus in a real Keycloak. Keycloak can't roll back, so each test
 * starts by emptying the tables it reads, leaving SUPER_ADMIN as the only role and putting the 12 default menus
 * back.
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

	// The real client, to put users, roles and menus in the test Keycloak
	@Autowired
	private KeycloakClient keycloakClient;

	@BeforeEach
	void startClean() {
		jdbc.update("DELETE FROM audit_log");
		jdbc.update("DELETE FROM users");
		KeycloakRoles.resetToSuperAdminOnly(keycloakClient);
		KeycloakMenus.resetToDefaults(keycloakClient);
	}

	// ---- GET /me ----

	@Test
	void meHasTheProfileFields() throws Exception {
		TestUser alice = insertUser("me-alice", "District 7");
		// Given out of A-Z order, so a missing sort shows
		giveRole(alice, insertRole("NURSE"));
		giveRole(alice, insertRole("DOCTOR"));

		Map<String, Object> expected = new HashMap<>();
		expected.put("id", alice.id().toString());
		expected.put("username", "me-alice");
		expected.put("email", "me-alice@x.com");
		expected.put("firstName", "Alice");
		expected.put("lastName", "Smith");
		expected.put("roles", List.of("DOCTOR", "NURSE"));
		expected.put("facilityScope", "District 7");

		getMe(alice)
				.andExpect(status().isOk())
				.andExpect(content().json(objectMapper.writeValueAsString(Map.of("data", expected)),
						JsonCompareMode.STRICT));
	}

	@Test
	void userWithoutRolesHasEmptyList() throws Exception {
		TestUser alice = insertUser("me-alice", null);

		getMe(alice)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.roles").isArray())
				.andExpect(jsonPath("$.data.roles").isEmpty())
				.andExpect(jsonPath("$.data.facilityScope").value((Object) null));
	}

	@Test
	void rolesComeFromKeycloakNotTheToken() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		giveRole(alice, insertRole("NURSE"));
		String token = tokens.forUserWithClaim(alice.keycloakId(), "realm_access", Map.of("roles", List.of("SUPER_ADMIN")));

		mockMvc.perform(get("/admin/v1/me").header("Authorization", "Bearer " + token))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.roles").value(contains("NURSE")));
	}

	@Test
	void meWritesNoAuditRowAndCallsNoGateway() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		giveRole(alice, insertRole("NURSE"));

		getMe(alice).andExpect(status().isOk()).andExpect(jsonPath("$.data.roles").value(contains("NURSE")));

		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
		verifyNoInteractions(gatewaySyncClient);
	}

	@Test
	void menusWriteNoAuditRowAndCallNoGateway() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		UUID nurse = insertRole("NURSE");
		giveRole(alice, nurse);
		linkMenu(nurse, "dashboard");

		getMenus(alice).andExpect(status().isOk()).andExpect(jsonPath("$.data[*].key").value(contains("dashboard")));

		assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class)).isZero();
		verifyNoInteractions(gatewaySyncClient);
	}

	// ---- GET /me/menus ----

	@Test
	void unionOfRolesEachOnceInSidebarOrder() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		UUID roleA = insertRole("ROLE_A");
		UUID roleB = insertRole("ROLE_B");
		linkMenu(roleA, "dashboard");
		linkMenu(roleA, "compliance");
		linkMenu(roleB, "exports");
		linkMenu(roleB, "compliance");
		giveRole(alice, roleA);
		giveRole(alice, roleB);

		getMenus(alice)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("dashboard", "compliance", "exports")));
	}

	@Test
	void sameSortOrderIsOrderedByKey() throws Exception {
		TestUser alice = insertUser("me-alice", null);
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
		giveRole(alice, role);

		getMenus(alice)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("zz-a", "zz-b", "zz-c", "zz-d", "zz-e")))
				.andExpect(jsonPath("$.data[0].children[*].key").value(
						contains("zz-detail-a", "zz-detail-b", "zz-detail-c", "zz-detail-d")));
	}

	@Test
	void detailIsNestedUnderItsNav() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		UUID role = insertRole("NURSE");
		linkMenu(role, "protocol-detail");
		linkMenu(role, "compliance");
		giveRole(alice, role);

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

		getMenus(alice)
				.andExpect(status().isOk())
				.andExpect(content().json(objectMapper.writeValueAsString(Map.of("data", List.of(nav))),
						JsonCompareMode.STRICT));
	}

	@Test
	void detailWithoutItsParentIsHidden() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		UUID role = insertRole("NURSE");
		linkMenu(role, "dashboard");
		linkMenu(role, "patient-detail");
		giveRole(alice, role);

		getMenus(alice)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("dashboard")))
				.andExpect(jsonPath("$.data[0].children").isEmpty());
	}

	@Test
	void inactiveMenuIsHidden() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		UUID role = insertRole("NURSE");
		linkMenu(role, "dashboard");
		linkMenu(role, "exports");
		giveRole(alice, role);
		deactivate("dashboard");

		getMenus(alice)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("exports")));
	}

	@Test
	void inactiveNavHidesItsDetail() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		UUID role = insertRole("NURSE");
		linkMenu(role, "compliance");
		linkMenu(role, "protocol-detail");
		giveRole(alice, role);
		deactivate("compliance");

		getMenus(alice)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data").isEmpty());
	}

	@Test
	void inactiveDetailUnderActiveNavIsHidden() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		UUID role = insertRole("NURSE");
		linkMenu(role, "compliance");
		linkMenu(role, "protocol-detail");
		giveRole(alice, role);
		deactivate("protocol-detail");

		getMenus(alice)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("compliance")))
				.andExpect(jsonPath("$.data[0].children").isEmpty());
	}

	@Test
	void rolesWithoutMenusGiveEmptyList() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		giveRole(alice, KeycloakRoles.id(keycloakClient, "SUPER_ADMIN"));

		getMenus(alice)
				.andExpect(status().isOk())
				.andExpect(content().json("{\"data\":[]}", JsonCompareMode.STRICT));
	}

	// ---- a role change on the same token ----

	@Test
	void roleChangeShowsOnTheSameToken() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		TestUser admin = insertUser("me-admin", null);
		UUID doctor = insertRole("DOCTOR");
		UUID nurse = insertRole("NURSE");
		linkMenu(doctor, "dashboard");
		linkMenu(nurse, "exports");
		giveRole(alice, doctor);
		// One token for the whole test; it says DOCTOR, like a token made before the change
		String aliceToken = tokens.forUserWithClaim(alice.keycloakId(), "realm_access", Map.of("roles", List.of("DOCTOR")));

		getMeWith(aliceToken).andExpect(jsonPath("$.data.roles").value(contains("DOCTOR")));
		getMenusWith(aliceToken).andExpect(jsonPath("$.data[*].key").value(contains("dashboard")));

		// Another admin gives alice NURSE too; a caller can't change their own roles
		mockMvc.perform(put("/admin/v1/users/" + alice.id() + "/roles")
				.header("Authorization", "Bearer " + tokens.forUser(admin.keycloakId()))
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(Map.of("roleIds", List.of(doctor, nurse)))))
				.andExpect(status().isOk());

		getMeWith(aliceToken).andExpect(jsonPath("$.data.roles").value(contains("DOCTOR", "NURSE")));
		getMenusWith(aliceToken).andExpect(jsonPath("$.data[*].key").value(contains("dashboard", "exports")));
	}

	@Test
	void realmRoleNotOursAddsNoRoleAndNoMenus() throws Exception {
		TestUser alice = insertUser("me-alice", null);
		UUID nurse = insertRole("NURSE");
		linkMenu(nurse, "dashboard");
		// A realm role without the cceAdmin mark, like the gateway's capability roles: not one of our roles
		UUID foreign = insertRealmRoleNotOurs("FOREIGN_ROLE");
		linkMenu(foreign, "exports");
		giveRole(alice, nurse);
		giveRole(alice, foreign);

		getMe(alice)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.roles").value(contains("NURSE")));
		getMenus(alice)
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

	private ResultActions getMenus(TestUser user) throws Exception {
		return mockMvc.perform(get("/admin/v1/me/menus")
				.header("Authorization", "Bearer " + tokens.forUser(user.keycloakId())));
	}

	private ResultActions getMe(TestUser user) throws Exception {
		return mockMvc.perform(get("/admin/v1/me")
				.header("Authorization", "Bearer " + tokens.forUser(user.keycloakId())));
	}

	/** A user's row in our table and its Keycloak twin, linked through users.keycloak_id. */
	private record TestUser(UUID id, String keycloakId) {
	}

	private TestUser insertUser(String username, String facilityScope) {
		String keycloakId = KeycloakUsers.create(keycloakClient, username);
		UUID id = jdbc.queryForObject("INSERT INTO users (keycloak_id, username, email, first_name, last_name,"
				+ " status, facility_scope) VALUES (?, ?, ?, 'Alice', 'Smith', 'ACTIVE', ?) RETURNING id", UUID.class,
				keycloakId, username, username + "@x.com", facilityScope);
		return new TestUser(id, keycloakId);
	}

	/** A role of this service, as POST /roles leaves it in Keycloak, without menus. */
	private UUID insertRole(String name) {
		return KeycloakRoles.create(keycloakClient, name, name, null);
	}

	/** A realm role without the cceAdmin mark; one left by an earlier test is deleted first. */
	private UUID insertRealmRoleNotOurs(String name) {
		Optional<KeycloakRole> left = keycloakClient.findRealmRoleByName(name);
		if (left.isPresent()) {
			keycloakClient.deleteRealmRole(left.get().id());
		}
		return UUID.fromString(keycloakClient.createRealmRole(name, Map.of()).id());
	}

	private void giveRole(TestUser user, UUID roleId) {
		String name = keycloakClient.findRealmRoleById(roleId.toString()).orElseThrow().name();
		keycloakClient.assignRealmRoles(user.keycloakId(), List.of(name));
	}

	private UUID menuId(String key) {
		return UUID.fromString(KeycloakMenus.find(keycloakClient, key).id());
	}

	private void linkMenu(UUID roleId, String menuKey) {
		keycloakClient.addComposites(roleId.toString(), List.of(menuId(menuKey).toString()));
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
