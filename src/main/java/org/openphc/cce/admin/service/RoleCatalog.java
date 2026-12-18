package org.openphc.cce.admin.service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.dto.RoleResponse;
import org.springframework.stereotype.Component;

/**
 * Reads this service's roles from Keycloak. Each role is a realm role marked cceAdmin=true, its other fields kept
 * as role attributes. Realm roles without the mark (Keycloak's own, the gateway's capability roles) are not ours.
 */
@Component
public class RoleCatalog {

	// Attribute names on a role's Keycloak realm role
	static final String CCE_ADMIN = "cceAdmin";
	static final String DISPLAY_NAME = "displayName";
	static final String DESCRIPTION = "description";
	static final String IS_SYSTEM = "isSystem";
	static final String CREATED_AT = "createdAt";
	static final String UPDATED_AT = "updatedAt";

	private static final Comparator<RoleResponse> BY_NAME = Comparator.comparing(RoleResponse::name);

	private final KeycloakClient keycloakClient;

	public RoleCatalog(KeycloakClient keycloakClient) {
		this.keycloakClient = keycloakClient;
	}

	/** Every role of this service, A to Z by name. */
	public List<RoleResponse> all() {
		List<RoleResponse> roles = new ArrayList<>();
		for (KeycloakRole role : keycloakClient.listRealmRoles()) {
			if (isOurs(role)) {
				roles.add(toRole(role));
			}
		}
		roles.sort(BY_NAME);
		return roles;
	}

	/** The role with this id; empty if there is none, or if the realm role isn't one of this service's. */
	public Optional<RoleResponse> findById(UUID id) {
		Optional<KeycloakRole> found = keycloakClient.findRealmRoleById(id.toString());
		if (found.isEmpty() || !isOurs(found.get())) {
			return Optional.empty();
		}
		return Optional.of(toRole(found.get()));
	}

	/** The role with this name; empty if there is none, or if the realm role isn't one of this service's. */
	public Optional<RoleResponse> findByName(String name) {
		Optional<KeycloakRole> found = keycloakClient.findRealmRoleByName(name);
		if (found.isEmpty() || !isOurs(found.get())) {
			return Optional.empty();
		}
		return Optional.of(toRole(found.get()));
	}

	/** The roles of ours this Keycloak user holds, A to Z by name. Other realm roles of the user are left out. */
	public List<RoleResponse> heldBy(String keycloakId) {
		Set<String> names = new HashSet<>(keycloakClient.listRealmRoleNames(keycloakId));
		List<RoleResponse> held = new ArrayList<>();
		for (RoleResponse role : all()) {
			if (names.contains(role.name())) {
				held.add(role);
			}
		}
		return held;
	}

	/** A role's fields as realm role attributes, the mark included. A role without a description has none. */
	public static Map<String, String> attributes(String displayName, String description, boolean isSystem,
			Instant createdAt, Instant updatedAt) {
		Map<String, String> attributes = new LinkedHashMap<>();
		attributes.put(CCE_ADMIN, "true");
		attributes.put(DISPLAY_NAME, displayName);
		if (description != null) {
			attributes.put(DESCRIPTION, description);
		}
		attributes.put(IS_SYSTEM, String.valueOf(isSystem));
		attributes.put(CREATED_AT, createdAt.toString());
		attributes.put(UPDATED_AT, updatedAt.toString());
		return attributes;
	}

	private boolean isOurs(KeycloakRole role) {
		return "true".equals(role.attributes().get(CCE_ADMIN));
	}

	private RoleResponse toRole(KeycloakRole role) {
		Map<String, String> attributes = role.attributes();
		return new RoleResponse(UUID.fromString(role.id()), role.name(), attributes.get(DISPLAY_NAME),
				attributes.get(DESCRIPTION), Boolean.parseBoolean(attributes.get(IS_SYSTEM)),
				instantOrNull(attributes.get(CREATED_AT)), instantOrNull(attributes.get(UPDATED_AT)));
	}

	private Instant instantOrNull(String text) {
		if (text == null) {
			return null;
		}
		return Instant.parse(text);
	}
}
