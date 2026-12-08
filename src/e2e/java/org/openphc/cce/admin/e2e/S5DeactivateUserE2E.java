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
 * Scenario S5: an admin deactivates a user. Keycloak disables the account, our status becomes INACTIVE and the role
 * assignments are kept for a later re-activation. The user's token from before still passes the gateway (the role
 * still has its rules) but our service refuses it; a new login is refused by Keycloak.
 * Every call goes through the real gateway (:8095). Creates its own role and user, with new names on every run.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S5DeactivateUserE2E {

	private final Api gateway = Api.gateway();
	private final Db db = new Db();
	private final Keycloak keycloak = new Keycloak();

	// New on every run, so earlier runs never get in the way
	private final String run = String.valueOf(System.currentTimeMillis());
	private final String role = "S5_ROLE_" + run;
	private final String username = "s5_user_" + run;
	private final String password = "Pw-" + run;

	private String adminToken;
	private String userId;
	private String keycloakId;
	private String tokenFromBefore;

	@BeforeAll
	void stackIsUp() {
		Api.requireRealGateway();
		adminToken = keycloak.adminToken();
	}

	/** Set-up: a user with one role, logged in, whose token works (GET /me passes the role's default rule). */
	@Test
	@Order(1)
	void activeUserWithAWorkingToken() {
		Reply created = gateway.post("/admin/v1/roles", adminToken, Map.of("name", role, "displayName", role));
		assertThat(created.status()).as("POST /roles").isEqualTo(201);
		String roleId = created.json().path("data").path("id").asText();

		Reply user = gateway.post("/admin/v1/users", adminToken, Map.of(
				"username", username, "email", username + "@cce.local",
				"firstName", "S5", "lastName", "User", "roleIds", List.of(roleId)));
		assertThat(user.status()).as("POST /users").isEqualTo(201);
		userId = user.json().path("data").path("id").asText();
		keycloakId = keycloak.userId(username);

		keycloak.setPassword(username, password);
		tokenFromBefore = keycloak.tokenFor(username, password);

		assertThat(gateway.get("/admin/v1/me", tokenFromBefore).status()).as("GET /me while ACTIVE").isEqualTo(200);
	}

	/** The admin deactivates the user. */
	@Test
	@Order(2)
	void deactivate() {
		Reply reply = gateway.patch("/admin/v1/users/" + userId + "/status", adminToken, Map.of("status", "INACTIVE"));

		assertThat(reply.status()).as("PATCH /users/{id}/status").isEqualTo(200);
	}

	/** Keycloak: the account is switched off. */
	@Test
	@Order(3)
	void keycloakAccountIsDisabled() {
		assertThat(keycloak.isEnabled(keycloakId)).as("Keycloak account enabled").isFalse();
	}

	/** Our DB: INACTIVE, the role kept for re-activation, one audit row. */
	@Test
	@Order(4)
	void statusIsInactiveAndRolesAreKept() {
		UUID id = UUID.fromString(userId);

		assertThat(db.column("SELECT status FROM users WHERE id = ?", id)).as("users.status")
				.containsExactly("INACTIVE");
		assertThat(db.count("SELECT count(*) FROM user_roles WHERE user_id = ?", id)).as("user_roles kept")
				.isEqualTo(1);
		assertThat(db.count("SELECT count(*) FROM audit_log WHERE action = 'USER_DEACTIVATED' AND entity_id = ?",
				userId)).as("USER_DEACTIVATED audit rows").isEqualTo(1);
	}

	/**
	 * The token from before is still valid for up to 5 minutes and its role still has rules, so the gateway lets it
	 * through; our service then finds the user INACTIVE and refuses it with its own 403.
	 */
	@Test
	@Order(5)
	void tokenFromBeforeIsRefusedByOurService() {
		Reply reply = gateway.get("/admin/v1/me", tokenFromBefore);

		assertThat(reply.status()).as("GET /me with the token from before").isEqualTo(403);
		// Our 403 has "error" as an object with a code; the gateway's has "error" as text
		assertThat(reply.json().path("error").path("code").asText()).as("403 comes from our service")
				.isEqualTo("FORBIDDEN");
		assertThat(reply.json().path("error").path("message").asText())
				.isEqualTo("Your account is not active. Ask an administrator to activate it.");
	}

	/** A new login is refused by Keycloak itself, with the same password that worked in step 1. */
	@Test
	@Order(6)
	void newLoginIsRefusedByKeycloak() {
		Keycloak.Login login = keycloak.login(username, password);

		assertThat(login.succeeded()).as("new login").isFalse();
		assertThat(login.page()).as("Keycloak's page").contains("Account is disabled");
	}
}
