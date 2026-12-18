package org.openphc.cce.admin.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.openphc.cce.admin.e2e.support.Api;
import org.openphc.cce.admin.e2e.support.Keycloak;
import org.openphc.cce.admin.e2e.support.Reply;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Scenario S1: a console user logs in and the sidebar is built from GET /admin/v1/me/menus, not a fixed list.
 * A user whose only role has the menus dashboard + compliance gets exactly those two. Every call goes through the
 * real gateway (:8095). Creates its own role and user, with new names on every run.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S1SidebarE2E {

	private final Api gateway = Api.gateway();
	private final Keycloak keycloak = new Keycloak();

	// New on every run, so earlier runs never get in the way
	private final String run = String.valueOf(System.currentTimeMillis());
	private final String role = "S1_FACILITY_ADMIN_" + run;
	private final String username = "s1_user_" + run;
	private final String password = "Pw-" + run;

	private String adminToken;
	private String roleId;
	private String userToken;

	@BeforeAll
	void stackIsUp() {
		Api.requireRealGateway();
		adminToken = keycloak.adminToken();
	}

	/** Set-up: a role with exactly the menus dashboard + compliance (it keeps its default GET /admin/v1/me/** rule). */
	@Test
	@Order(1)
	void roleWithTwoMenus() {
		Reply created = gateway.post("/admin/v1/roles", adminToken, Map.of("name", role, "displayName", role));
		assertThat(created.status()).as("POST /roles").isEqualTo(201);
		roleId = created.json().path("data").path("id").asText();

		Reply menus = gateway.put("/admin/v1/roles/" + roleId + "/menus", adminToken,
				Map.of("menuIds", List.of(menuId("dashboard"), menuId("compliance"))));
		assertThat(menus.status()).as("PUT /roles/{id}/menus").isEqualTo(200);
	}

	/** Set-up: a user who has only this role, logged in the way a browser does. */
	@Test
	@Order(2)
	void userWithThatRoleLogsIn() {
		Reply reply = gateway.post("/admin/v1/users", adminToken, Map.of(
				"username", username, "email", username + "@cce.local",
				"firstName", "S1", "lastName", "User", "roleIds", List.of(roleId)));
		assertThat(reply.status()).as("POST /users").isEqualTo(201);

		keycloak.setPassword(username, password);
		userToken = keycloak.tokenFor(username, password);
	}

	/** The console's first two calls after login; both pass the gateway thanks to the role's default rule. */
	@Test
	@Order(3)
	void headerLoads() {
		Reply reply = gateway.get("/admin/v1/me", userToken);

		assertThat(reply.status()).as("GET /me").isEqualTo(200);
		assertThat(reply.json().path("data").path("username").asText()).as("who am I").isEqualTo(username);
	}

	/** The sidebar: exactly the role's two menus, in sidebar order (dashboard 10, compliance 20). */
	@Test
	@Order(4)
	void sidebarHasExactlyTheRolesTwoMenus() {
		Reply reply = gateway.get("/admin/v1/me/menus", userToken);

		assertThat(reply.status()).as("GET /me/menus").isEqualTo(200);
		assertThat(keysOf(reply.json().path("data"))).as("sidebar menus").containsExactly("dashboard", "compliance");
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

	/** The key of every top-level sidebar item, in the order the reply gives them. */
	private List<String> keysOf(JsonNode items) {
		List<String> keys = new ArrayList<>();
		for (JsonNode item : items) {
			keys.add(item.path("key").asText());
		}
		return keys;
	}
}
