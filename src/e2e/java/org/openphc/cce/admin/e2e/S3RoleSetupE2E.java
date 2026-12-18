package org.openphc.cce.admin.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.openphc.cce.admin.e2e.support.Api;
import org.openphc.cce.admin.e2e.support.Db;
import org.openphc.cce.admin.e2e.support.Keycloak;
import org.openphc.cce.admin.e2e.support.Reply;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Scenario S3: an admin creates and sets up a role, and the gateway enforces it.
 * Every call goes through the real gateway (:8095). Creates its own role and user, with new names on every run.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S3RoleSetupE2E {

	private final Api gateway = Api.gateway();
	private final Db db = new Db();
	private final Keycloak keycloak = new Keycloak();

	// New on every run, so earlier runs never get in the way
	private final String run = String.valueOf(System.currentTimeMillis());
	private final String role = "FACILITY_ADMIN_" + run;
	private final String username = "s3_user_" + run;
	private final String password = "Pw-" + run;

	private String adminToken;
	private String roleId;
	private String userId;
	private String userToken;

	@BeforeAll
	void stackIsUp() {
		Api.requireRealGateway();
		adminToken = keycloak.adminToken();
	}

	/** Flow 1: role row, default permission row, audit row, and the realm role straight away. */
	@Test
	@Order(1)
	void createRole() {
		Reply reply = gateway.post("/admin/v1/roles", adminToken,
				Map.of("name", role, "displayName", "Facility Admin " + run));

		assertThat(reply.status()).as("POST /roles").isEqualTo(201);
		roleId = reply.json().path("data").path("id").asText();

		assertThat(db.column("SELECT http_method || ' ' || uri_pattern FROM api_permissions WHERE permission_name = ?",
				role)).as("default permission row").containsExactly("GET /admin/v1/me/**");
		assertThat(auditRows("ROLE_CREATED")).as("ROLE_CREATED audit rows").isEqualTo(1);
		assertThat(keycloak.realmRoleExists(role)).as("realm role in Keycloak").isTrue();
		assertThat(keycloak.realmRoleId(role)).as("role id = Keycloak id").isEqualTo(roleId);
		assertThat(keycloak.isMarkedAsOurs(role)).as("marked cceAdmin=true").isTrue();
	}

	/** Flow 2: the realm role holds the two menus, and one audit row; no sync needed. */
	@Test
	@Order(2)
	void giveItMenus() {
		String dashboard = menuId("dashboard");
		String compliance = menuId("compliance");

		Reply reply = gateway.put("/admin/v1/roles/" + roleId + "/menus", adminToken,
				Map.of("menuIds", List.of(dashboard, compliance)));

		assertThat(reply.status()).as("PUT /roles/{id}/menus").isEqualTo(200);
		assertThat(keycloak.menuKeysOf(role)).as("menus inside the realm role")
				.containsExactly("compliance", "dashboard");
		assertThat(auditRows("ROLE_MENUS_UPDATED")).as("ROLE_MENUS_UPDATED audit rows").isEqualTo(1);
	}

	/** Flow 3: the role's rules become /me/** and /users; the gateway reloads them on the sync. */
	@Test
	@Order(3)
	void giveItPermissionToListUsers() {
		Reply reply = gateway.put("/admin/v1/roles/" + roleId + "/permissions", adminToken,
				Map.of("permissions", List.of(
						Map.of("httpMethod", "GET", "uriPattern", "/admin/v1/me/**"),
						Map.of("httpMethod", "GET", "uriPattern", "/admin/v1/users"))));

		assertThat(reply.status()).as("PUT /roles/{id}/permissions").isEqualTo(200);
		assertThat(db.count("SELECT count(*) FROM api_permissions WHERE permission_name = ?", role))
				.as("api_permissions rows").isEqualTo(2);
		assertThat(auditRows("ROLE_PERMISSIONS_UPDATED")).as("ROLE_PERMISSIONS_UPDATED audit rows").isEqualTo(1);
	}

	/** Set-up for Flow 4: a user who has only this role, logged in. */
	@Test
	@Order(4)
	void createUserWithOnlyThisRole() {
		Reply reply = gateway.post("/admin/v1/users", adminToken, Map.of(
				"username", username, "email", username + "@cce.local",
				"firstName", "S3", "lastName", "User", "roleIds", List.of(roleId)));

		assertThat(reply.status()).as("POST /users").isEqualTo(201);
		userId = reply.json().path("data").path("id").asText();

		keycloak.setPassword(username, password);
		userToken = keycloak.tokenFor(username, password);
	}

	/** Flow 4: the rule GET /admin/v1/users matches, so the gateway lets it through. */
	@Test
	@Order(5)
	void gatewayLetsThroughListUsers() {
		Reply reply = gateway.get("/admin/v1/users", userToken);

		assertThat(reply.status()).as("GET /users with the new role").isEqualTo(200);
	}

	/** Flow 4: no rule for POST, so the gateway refuses it itself; our service never sees the call. */
	@Test
	@Order(6)
	void gatewayBlocksCreateRole() {
		Reply reply = gateway.post("/admin/v1/roles", userToken, Map.of("name", "NOT_ALLOWED", "displayName", "x"));

		assertThat(reply.status()).as("POST /roles with the new role").isEqualTo(403);
		// The gateway's 403 has "error" as text; ours has "error" as an object with a code
		assertThat(reply.json().path("error").isTextual()).as("403 comes from the gateway").isTrue();
		assertThat(reply.json().path("message").asText()).isEqualTo("Access denied: Insufficient permissions");
	}

	/** Flow 4: the rule /admin/v1/users has no /*, so one user's details are refused. */
	@Test
	@Order(7)
	void gatewayBlocksOneUsersDetails() {
		Reply reply = gateway.get("/admin/v1/users/" + userId, userToken);

		assertThat(reply.status()).as("GET /users/{id} with the new role").isEqualTo(403);
	}

	private long auditRows(String action) {
		return db.count("SELECT count(*) FROM audit_log WHERE action = ? AND entity_id = ?", action, roleId);
	}

	/** A menu's id (its Keycloak id), read from GET /menus the way the console does. */
	private String menuId(String key) {
		Reply reply = gateway.get("/admin/v1/menus", adminToken);
		assertThat(reply.status()).as("GET /menus").isEqualTo(200);
		String id = findMenuId(reply.json().path("data"), key);
		assertThat(id).as("menu " + key + " in GET /menus").isNotNull();
		return id;
	}

	// GET /menus is a tree: NAVs at the top, their DETAILs in children
	private String findMenuId(JsonNode menus, String key) {
		for (JsonNode menu : menus) {
			if (key.equals(menu.path("key").asText())) {
				return menu.path("id").asText();
			}
			String inChildren = findMenuId(menu.path("children"), key);
			if (inChildren != null) {
				return inChildren;
			}
		}
		return null;
	}
}
