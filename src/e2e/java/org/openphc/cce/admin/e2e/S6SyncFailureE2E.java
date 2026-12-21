package org.openphc.cce.admin.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.openphc.cce.admin.e2e.support.Api;
import org.openphc.cce.admin.e2e.support.Db;
import org.openphc.cce.admin.e2e.support.Keycloak;
import org.openphc.cce.admin.e2e.support.LocalGateway;
import org.openphc.cce.admin.e2e.support.Reply;

/**
 * Scenario S6: the gateway sync fails, the change stays saved, and the admin re-syncs by hand once the gateway is
 * back, before the role is given to anyone. While the gateway is stopped, calls go straight to the service (:8085).
 * Stops and starts the real gateway; always leaves it running, also when a step fails.
 * Creates its own role, with a new name on every run.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S6SyncFailureE2E {

	private final Api service = Api.service();
	private final Db db = new Db();
	private final Keycloak keycloak = new Keycloak();

	// New on every run, so earlier runs never get in the way
	private final String run = String.valueOf(System.currentTimeMillis());
	private final String role = "S6_ROLE_" + run;

	private String adminToken;
	private String roleId;

	@BeforeAll
	void stackIsUp() {
		Api.requireRealGateway();
		adminToken = keycloak.adminToken();
	}

	/** Safety net: whatever happened, the gateway is running again when the scenario ends. */
	@AfterAll
	void gatewayIsRunningAgain() {
		if (!LocalGateway.isUp()) {
			LocalGateway.start();
		}
	}

	@Test
	@Order(1)
	void gatewayStops() {
		LocalGateway.stop();

		assertThat(LocalGateway.isUp()).as("something on :8095").isFalse();
	}

	/** Creating a role needs a sync: the realm role and its default rule are saved, but 502. */
	@Test
	@Order(2)
	void createRoleWhileGatewayIsDown() {
		Reply reply = service.post("/admin/v1/roles", adminToken, Map.of("name", role, "displayName", role));

		assertThat(reply.status()).as("POST /roles straight to the service").isEqualTo(502);
		assertThat(reply.json().path("error").path("code").asText()).isEqualTo("KEYCLOAK_SYNC_FAILED");
		// The service creates the realm role itself, before the sync
		assertThat(keycloak.realmRoleExists(role)).as("realm role in Keycloak").isTrue();
		assertThat(keycloak.isMarkedAsOurs(role)).as("marked cceAdmin=true").isTrue();
		roleId = keycloak.realmRoleId(role);
		assertThat(reply.json().path("error").path("message").asText()).as("502 message")
				.startsWith("Role created. Gateway not reachable at http://localhost:8095.")
				.endsWith("Retry with POST /admin/v1/roles/" + roleId + "/sync.");
		assertThat(db.column("SELECT http_method || ' ' || uri_pattern FROM api_permissions WHERE permission_name = ?",
				role)).as("default permission row").containsExactly("GET /admin/v1/me/**");
	}

	/** Saving permissions: 502 "Permissions saved. Gateway not reachable …", and the rows and audit row stay. */
	@Test
	@Order(3)
	void savePermissionsWhileGatewayIsDown() {
		Reply reply = service.put("/admin/v1/roles/" + roleId + "/permissions", adminToken,
				Map.of("permissions", List.of(
						Map.of("httpMethod", "GET", "uriPattern", "/admin/v1/me/**"),
						Map.of("httpMethod", "GET", "uriPattern", "/admin/v1/users"))));

		assertThat(reply.status()).as("PUT /roles/{id}/permissions straight to the service").isEqualTo(502);
		assertThat(reply.json().path("error").path("code").asText()).isEqualTo("KEYCLOAK_SYNC_FAILED");
		assertThat(reply.json().path("error").path("message").asText()).as("502 message")
				.startsWith("Permissions saved. Gateway not reachable at http://localhost:8095.")
				.endsWith("Retry with POST /admin/v1/roles/" + roleId + "/sync.");

		assertThat(db.count("SELECT count(*) FROM api_permissions WHERE permission_name = ?", role))
				.as("api_permissions rows saved").isEqualTo(2);
		assertThat(db.count("SELECT count(*) FROM audit_log WHERE action = 'ROLE_PERMISSIONS_UPDATED'"
				+ " AND entity_id = ?", roleId)).as("ROLE_PERMISSIONS_UPDATED audit rows").isEqualTo(1);
	}

	@Test
	@Order(4)
	void gatewayStartsAgain() {
		LocalGateway.start();

		Api.requireRealGateway();
	}

	/** The admin's Re-sync: 204, and the gateway writes the role's rules into its realm role's description. */
	@Test
	@Order(5)
	void reSyncByHand() {
		Reply reply = Api.gateway().post("/admin/v1/roles/" + roleId + "/sync", adminToken, null);

		assertThat(reply.status()).as("POST /roles/{id}/sync").isEqualTo(204);
		assertThat(keycloak.realmRoleDescription(role)).as("description written by the gateway sync")
				.startsWith("Allows")
				.contains("/admin/v1/users");
	}

	/** Syncs keep working: the gateway's sync must not delete the role this service needs to call it. */
	@Test
	@Order(6)
	void syncRoleSurvivesTheSync() {
		Reply again = Api.gateway().post("/admin/v1/roles/" + roleId + "/sync", adminToken, null);
		assertThat(again.status()).as("second POST /roles/{id}/sync").isEqualTo(204);

		assertThat(keycloak.realmRoleExists("permission-sync")).as("realm role permission-sync").isTrue();
		String serviceAccount = keycloak.userId("service-account-cce-admin-service");
		assertThat(keycloak.realmRolesOf(serviceAccount)).as("roles of our service account").contains("permission-sync");
	}
}
