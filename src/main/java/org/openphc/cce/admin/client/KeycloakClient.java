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

	/**
	 * Creates a role on this service's own Keycloak client. Throws KeycloakConflictException when the client
	 * already has a role with this name.
	 */
	KeycloakRole createClientRole(String name, Map<String, String> attributes);

	/** The role of this service's client with this id; empty if there is none, or if the id is any other role's. */
	Optional<KeycloakRole> findClientRoleById(String id);

	/** Every role of this service's client, with its attributes. */
	List<KeycloakRole> listClientRoles();

	/** Replaces the client role's attributes with these; its name stays. */
	void updateClientRoleAttributes(String id, Map<String, String> attributes);

	/**
	 * Deletes the client role; Keycloak also takes it out of every realm role that contains it. One already gone
	 * counts as deleted.
	 */
	void deleteClientRole(String id);

	/**
	 * The ids of the roles of this service's client that this realm role contains. Ids only: Keycloak sends these
	 * roles without their attributes; listClientRoles() has them.
	 */
	List<String> listCompositeClientRoleIds(String realmRoleId);

	/** Puts these client roles inside the realm role. One it already contains is fine. */
	void addComposites(String realmRoleId, List<String> clientRoleIds);

	/** Takes these client roles out of the realm role. One it doesn't contain is fine. */
	void removeComposites(String realmRoleId, List<String> clientRoleIds);

	/** The user with this id; empty if there is none. */
	Optional<KeycloakUser> findUserById(String keycloakId);

	/**
	 * Every user whose attribute has exactly this value, all pages read. Searching, filtering and paging further
	 * is the caller's job: Keycloak can't combine a text search with an attribute filter.
	 */
	List<KeycloakUser> listUsersWithAttribute(String name, String value);

	/** The ids of every user given this realm role directly, all pages read. */
	List<String> listUserIdsWithRealmRole(String roleName);

	/** Names of the realm roles given to the user directly, Keycloak's default-roles-* included. */
	List<String> listRealmRoleNames(String keycloakId);

	/** Sets these attributes on the user; attributes not named here, and every other field, stay. */
	void setUserAttributes(String keycloakId, Map<String, String> attributes);

	/** Ends every Keycloak session of the user, so their refresh tokens stop working at once. */
	void logoutUser(String keycloakId);
}
