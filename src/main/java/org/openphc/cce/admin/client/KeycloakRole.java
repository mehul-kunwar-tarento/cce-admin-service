package org.openphc.cce.admin.client;

import java.util.Map;

/**
 * The parts of a Keycloak role this service uses. Keycloak allows several values per attribute; every attribute
 * this service writes has exactly one, so each is a single string here.
 */
public record KeycloakRole(String id, String name, Map<String, String> attributes) {
}
