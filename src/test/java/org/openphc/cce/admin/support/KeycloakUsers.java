package org.openphc.cce.admin.support;

import java.util.Optional;

import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakUser;

/** Test helpers for users in the shared test Keycloak, which keeps them between tests and classes. */
public final class KeycloakUsers {

	private KeycloakUsers() {
	}

	/**
	 * A Keycloak user with this username; one left by an earlier test is deleted first, so tests can use fixed
	 * names. Returns the new user's Keycloak id.
	 */
	public static String create(KeycloakClient keycloakClient, String username) {
		Optional<KeycloakUser> left = keycloakClient.findUserByUsername(username);
		if (left.isPresent()) {
			keycloakClient.deleteUser(left.get().id());
		}
		return keycloakClient.createUser(username, username + "@x.com", "Alice", "Smith");
	}
}
