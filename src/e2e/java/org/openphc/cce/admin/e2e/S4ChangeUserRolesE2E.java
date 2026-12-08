package org.openphc.cce.admin.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

/**
 * Scenario S4: an admin changes a user's roles by sending the full new set. The service works out the difference
 * and gives or takes only those realm roles in Keycloak: [A, B] → [B, C] gives C and takes A, B stays.
 * Every call goes through the real gateway (:8095). Creates its own roles and user, with new names on every run.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S4ChangeUserRolesE2E {

	private final Api gateway = Api.gateway();
	private final Db db = new Db();
	private final Keycloak keycloak = new Keycloak();

	// New on every run, so earlier runs never get in the way; A, B, C sort in that order
	private final String run = String.valueOf(System.currentTimeMillis());
	private final String prefix = "S4_" + run + "_";
	private final String roleA = prefix + "A";
	private final String roleB = prefix + "B";
	private final String roleC = prefix + "C";
	private final String username = "s4_user_" + run;

	private String adminToken;
	private String roleAId;
	private String roleBId;
	private String roleCId;
	private String userId;
	private String keycloakId;

	@BeforeAll
	void stackIsUp() {
		Api.requireRealGateway();
		adminToken = keycloak.adminToken();
	}

	/** Set-up: three roles, and a user who starts with A and B. */
	@Test
	@Order(1)
	void userStartsWithRolesAAndB() {
		roleAId = createRole(roleA);
		roleBId = createRole(roleB);
		roleCId = createRole(roleC);

		Reply reply = gateway.post("/admin/v1/users", adminToken, Map.of(
				"username", username, "email", username + "@cce.local",
				"firstName", "S4", "lastName", "User", "roleIds", List.of(roleAId, roleBId)));
		assertThat(reply.status()).as("POST /users").isEqualTo(201);
		userId = reply.json().path("data").path("id").asText();
		keycloakId = keycloak.userId(username);

		assertThat(scenarioRolesInKeycloak()).as("realm roles in Keycloak before").containsExactly(roleA, roleB);
	}

	/** The change: the full new set [B, C] in one call. */
	@Test
	@Order(2)
	void replaceTheSetWithBAndC() {
		Reply reply = gateway.put("/admin/v1/users/" + userId + "/roles", adminToken,
				Map.of("roleIds", List.of(roleBId, roleCId)));

		assertThat(reply.status()).as("PUT /users/{id}/roles").isEqualTo(200);
	}

	/** Keycloak: C given, A taken away, B untouched. */
	@Test
	@Order(3)
	void keycloakRoleMappingsAreTheNewSet() {
		assertThat(scenarioRolesInKeycloak()).as("realm roles in Keycloak after").containsExactly(roleB, roleC);
	}

	/** Our DB: user_roles is the new set, and one audit row shows before and after. */
	@Test
	@Order(4)
	void ourDatabaseHasTheNewSetAndOneAuditRow() {
		assertThat(db.column("SELECT r.name FROM user_roles ur JOIN roles r ON r.id = ur.role_id"
				+ " WHERE ur.user_id = ? ORDER BY r.name", UUID.fromString(userId)))
				.as("user_roles").containsExactly(roleB, roleC);

		assertThat(db.count("SELECT count(*) FROM audit_log WHERE action = 'USER_ROLES_UPDATED' AND entity_id = ?",
				userId)).as("USER_ROLES_UPDATED audit rows").isEqualTo(1);
		assertThat(db.column("SELECT before ->> 'roles' FROM audit_log"
				+ " WHERE action = 'USER_ROLES_UPDATED' AND entity_id = ?", userId))
				.as("audit before").containsExactly("[\"" + roleA + "\", \"" + roleB + "\"]");
		assertThat(db.column("SELECT after ->> 'roles' FROM audit_log"
				+ " WHERE action = 'USER_ROLES_UPDATED' AND entity_id = ?", userId))
				.as("audit after").containsExactly("[\"" + roleB + "\", \"" + roleC + "\"]");
	}

	private String createRole(String name) {
		Reply reply = gateway.post("/admin/v1/roles", adminToken, Map.of("name", name, "displayName", name));
		assertThat(reply.status()).as("POST /roles " + name).isEqualTo(201);
		return reply.json().path("data").path("id").asText();
	}

	/** The user's realm roles made by this scenario, A to Z (Keycloak's built-in default role left out). */
	private List<String> scenarioRolesInKeycloak() {
		List<String> roles = new ArrayList<>();
		for (String name : keycloak.realmRolesOf(keycloakId)) {
			if (name.startsWith(prefix)) {
				roles.add(name);
			}
		}
		roles.sort(null);
		return roles;
	}
}
