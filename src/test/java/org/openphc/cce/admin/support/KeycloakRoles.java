package org.openphc.cce.admin.support;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;

import org.openphc.cce.admin.bootstrap.SuperAdminRoleRunner;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.service.RoleCatalog;

/**
 * Test helpers for this service's roles in the shared test Keycloak. Keycloak has no rollback, so a test that
 * needs a known set of roles calls resetToSuperAdminOnly() first instead.
 */
public final class KeycloakRoles {

	private KeycloakRoles() {
	}

	/**
	 * Deletes every realm role marked as this service's except SUPER_ADMIN, and marks SUPER_ADMIN. Test classes
	 * run one at a time, so no other test sees the roles while this runs.
	 */
	public static void resetToSuperAdminOnly(KeycloakClient keycloakClient) {
		for (KeycloakRole role : keycloakClient.listRealmRoles()) {
			boolean ours = "true".equals(role.attributes().get("cceAdmin"));
			if (ours && !role.name().equals(SuperAdminRoleRunner.SUPER_ADMIN)) {
				keycloakClient.deleteRealmRole(role.id());
			}
		}
		new SuperAdminRoleRunner(keycloakClient).run(null);
	}

	/**
	 * A role of this service, as POST /roles leaves it in Keycloak. A realm role left by an earlier test under
	 * the same name is deleted first, so tests can use fixed names.
	 */
	public static UUID create(KeycloakClient keycloakClient, String name, String displayName, String description) {
		Optional<KeycloakRole> left = keycloakClient.findRealmRoleByName(name);
		if (left.isPresent()) {
			keycloakClient.deleteRealmRole(left.get().id());
		}
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		KeycloakRole role = keycloakClient.createRealmRole(name,
				RoleCatalog.attributes(displayName, description, false, now, now));
		return UUID.fromString(role.id());
	}

	/** The id of the realm role with this name; fails the test if there is none. */
	public static UUID id(KeycloakClient keycloakClient, String name) {
		return UUID.fromString(keycloakClient.findRealmRoleByName(name).orElseThrow().id());
	}
}
