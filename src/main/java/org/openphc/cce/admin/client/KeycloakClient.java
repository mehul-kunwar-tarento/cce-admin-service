package org.openphc.cce.admin.client;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** What this service asks of Keycloak's Admin API. Every method throws KeycloakException when Keycloak fails. */
public interface KeycloakClient {

	/** The user with exactly this username; empty if there is none. */
	Optional<KeycloakUser> findUserByUsername(String username);

	/** Whether the user has this realm role directly, through a composite role or through a group. */
	boolean hasRealmRole(String keycloakId, String roleName);

	/**
	 * Creates an enabled account with no password; Keycloak makes the user set one at first login. Returns the
	 * new account's id. Throws KeycloakConflictException when Keycloak already has the username or email, and
	 * KeycloakRejectedException when it refuses a value (e.g. a name with '<').
	 */
	String createUser(String username, String email, String firstName, String lastName);

	/**
	 * Gives the user these realm roles in one call; a role the user already has is skipped. Throws
	 * KeycloakException naming any role Keycloak lacks.
	 */
	void assignRealmRoles(String keycloakId, List<String> roleNames);

	/** Deletes the account. One that is already gone counts as deleted. */
	void deleteUser(String keycloakId);

	/**
	 * Changes the account's email and names; everything else (enabled, required actions, roles) stays. Throws
	 * KeycloakConflictException when another Keycloak account has the email, KeycloakRejectedException when
	 * Keycloak refuses a value.
	 */
	void updateUser(String keycloakId, String email, String firstName, String lastName);

	/** Opens (true) or closes (false) the account; everything else stays. */
	void setEnabled(String keycloakId, boolean enabled);

	/** Takes these realm roles away in one call. A role the user doesn't have counts as removed. */
	void removeRealmRoles(String keycloakId, List<String> roleNames);

	/** Has Keycloak email the user a link to set a new password (required action UPDATE_PASSWORD). */
	void sendUpdatePasswordEmail(String keycloakId);

	/**
	 * Creates a realm role with these attributes and no description (the gateway sync writes that). Throws
	 * KeycloakConflictException when a realm role with this name exists.
	 */
	KeycloakRole createRealmRole(String name, Map<String, String> attributes);

	/** The realm role with this id; empty if there is none, or if the id belongs to a client role. */
	Optional<KeycloakRole> findRealmRoleById(String id);

	/** The realm role with exactly this name; empty if there is none. */
	Optional<KeycloakRole> findRealmRoleByName(String name);

	/** Every realm role of the realm with its attributes, Keycloak's own and other services' included. */
	List<KeycloakRole> listRealmRoles();

	/** Replaces the role's attributes with these; its name, description and composites stay. */
	void updateRealmRoleAttributes(String id, Map<String, String> attributes);

	/** Deletes the realm role; Keycloak takes it away from every user who had it. One already gone counts as deleted. */
	void deleteRealmRole(String id);
}
