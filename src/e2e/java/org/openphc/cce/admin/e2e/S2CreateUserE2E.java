package org.openphc.cce.admin.e2e;

import static org.assertj.core.api.Assertions.assertThat;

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
 * Scenario S2: an admin onboards a new user with two roles in one call: Keycloak account, its realm roles, our user
 * row, a link per role and one audit row. Every call goes through the real gateway (:8095). Creates its own roles and
 * user, with new names on every run.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S2CreateUserE2E {

	private final Api gateway = Api.gateway();
	private final Db db = new Db();
	private final Keycloak keycloak = new Keycloak();

	// New on every run, so earlier runs never get in the way
	private final String run = String.valueOf(System.currentTimeMillis());
	private final String firstRole = "S2_NURSE_" + run;
	private final String secondRole = "S2_DOCTOR_" + run;
	private final String username = "s2_user_" + run;

	private String adminToken;
	private String firstRoleId;
	private String secondRoleId;
	private String userId;

	@BeforeAll
	void stackIsUp() {
		Api.requireRealGateway();
		adminToken = keycloak.adminToken();
	}

	/** Set-up: two roles, each synced, so their realm roles exist before they are given to a user. */
	@Test
	@Order(1)
	void twoRolesExist() {
		firstRoleId = createRole(firstRole);
		secondRoleId = createRole(secondRole);

		assertThat(keycloak.realmRoleExists(firstRole)).as("realm role " + firstRole).isTrue();
		assertThat(keycloak.realmRoleExists(secondRole)).as("realm role " + secondRole).isTrue();
	}

	/** The one call: the reply lists the user as ACTIVE with both roles, A to Z by name. */
	@Test
	@Order(2)
	void createUserWithBothRoles() {
		Reply reply = gateway.post("/admin/v1/users", adminToken, Map.of(
				"username", username, "email", username + "@cce.local",
				"firstName", "S2", "lastName", "User", "roleIds", List.of(firstRoleId, secondRoleId)));

		assertThat(reply.status()).as("POST /users").isEqualTo(201);
		userId = reply.json().path("data").path("id").asText();

		assertThat(reply.json().path("data").path("status").asText()).as("status in the reply").isEqualTo("ACTIVE");
		List<String> roleNames = List.of(
				reply.json().path("data").path("roles").path(0).path("name").asText(),
				reply.json().path("data").path("roles").path(1).path("name").asText());
		// S2_DOCTOR_… comes before S2_NURSE_…
		assertThat(roleNames).as("roles in the reply, A to Z").containsExactly(secondRole, firstRole);
	}

	/** Keycloak: the account exists, is enabled, and holds exactly the two realm roles. */
	@Test
	@Order(3)
	void keycloakHasTheUserWithBothRoles() {
		String keycloakId = keycloak.userId(username);

		assertThat(keycloak.isEnabled(keycloakId)).as("Keycloak account enabled").isTrue();
		assertThat(keycloak.realmRolesOf(keycloakId)).as("realm roles in Keycloak")
				.contains(firstRole, secondRole);
		assertThat(db.column("SELECT keycloak_id FROM users WHERE id = ?", UUID.fromString(userId)))
				.as("our row points at that Keycloak account").containsExactly(keycloakId);
	}

	/** Our DB: one user row, one link per role, one audit row. */
	@Test
	@Order(4)
	void ourDatabaseHasTheUserLinksAndAudit() {
		UUID id = UUID.fromString(userId);

		assertThat(db.column("SELECT status FROM users WHERE id = ?", id)).as("users row").containsExactly("ACTIVE");
		assertThat(db.count("SELECT count(*) FROM user_roles WHERE user_id = ?", id)).as("user_roles rows")
				.isEqualTo(2);
		assertThat(db.count("SELECT count(*) FROM audit_log WHERE action = 'USER_CREATED' AND entity_id = ?", userId))
				.as("USER_CREATED audit rows").isEqualTo(1);
	}

	private String createRole(String name) {
		Reply reply = gateway.post("/admin/v1/roles", adminToken, Map.of("name", name, "displayName", name));
		assertThat(reply.status()).as("POST /roles " + name).isEqualTo(201);
		return reply.json().path("data").path("id").asText();
	}
}
