package org.openphc.cce.admin.client;

import java.util.Map;

/**
 * The parts of a Keycloak user this service uses. createdTimestamp is Keycloak's, in milliseconds since 1970.
 * Attributes hold one value each, as for KeycloakRole.
 */
public record KeycloakUser(String id, String username, String email, String firstName, String lastName,
		boolean enabled, Long createdTimestamp, Map<String, String> attributes) {
}
