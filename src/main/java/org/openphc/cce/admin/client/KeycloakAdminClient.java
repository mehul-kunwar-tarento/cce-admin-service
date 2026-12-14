package org.openphc.cce.admin.client;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.jboss.resteasy.client.jaxrs.ResteasyClient;
import org.jboss.resteasy.client.jaxrs.ResteasyClientBuilder;
import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.CreatedResponseUtil;
import org.keycloak.admin.client.JacksonProvider;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.KeycloakBuilder;
import org.keycloak.admin.client.resource.RoleScopeResource;
import org.keycloak.admin.client.resource.RolesResource;
import org.keycloak.representations.idm.ClientRepresentation;
import org.keycloak.representations.idm.RoleRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.openphc.cce.admin.config.KeycloakProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.core.Response;

/** KeycloakClient on Keycloak's own Java library, logged in as this service's service account. */
@Component
public class KeycloakAdminClient implements KeycloakClient {

	// Longest wait for Keycloak to connect, and again to answer, before it counts as unreachable
	static final Duration TIMEOUT = Duration.ofSeconds(10);

	// Users per call when reading a whole list from Keycloak
	static final int PAGE_SIZE = 100;

	// Keycloak's name for "the user must set a new password at the next login"
	private static final String UPDATE_PASSWORD = "UPDATE_PASSWORD";

	private final Keycloak keycloak;
	// Reads Keycloak's error bodies only; requests and answers go through Keycloak's own JSON setup
	private final ObjectMapper objectMapper = new ObjectMapper();
	private final String realm;
	private final String baseUrl;
	// This service's own client, which also holds the client roles
	private final String clientId;
	private String ownClientUuid;

	// Two constructors, so Spring is told which one to use
	@Autowired
	public KeycloakAdminClient(KeycloakProperties properties) {
		this(properties, TIMEOUT);
	}

	/** Tests pass a shorter timeout. */
	KeycloakAdminClient(KeycloakProperties properties, Duration timeout) {
		this.realm = properties.realm();
		this.baseUrl = properties.baseUrl();
		this.clientId = properties.clientId();
		// Building does not connect; the first call fetches a token, then makes the request
		this.keycloak = KeycloakBuilder.builder()
				.serverUrl(properties.baseUrl())
				.realm(properties.realm())
				// This service's own login (no person): client id + secret
				.grantType(OAuth2Constants.CLIENT_CREDENTIALS)
				.clientId(properties.clientId())
				.clientSecret(properties.clientSecret())
				.resteasyClient(httpClient(timeout))
				.build();
	}

	@Override
	public Optional<KeycloakUser> findUserByUsername(String username) {
		List<UserRepresentation> found;
		try {
			// true = exact match; without it Keycloak also returns e.g. superadmin2 for superadmin
			found = keycloak.realm(realm).users().searchByUsername(username, true);
		} catch (RuntimeException e) {
			throw failure("find user " + username, e);
		}
		if (found.isEmpty()) {
			return Optional.empty();
		}
		return Optional.of(toKeycloakUser(found.get(0)));
	}

	@Override
	public boolean hasRealmRole(String keycloakId, String roleName) {
		List<RoleRepresentation> roles;
		try {
			// Effective = given directly, through a composite role or through a group
			roles = keycloak.realm(realm).users().get(keycloakId).roles().realmLevel().listEffective();
		} catch (RuntimeException e) {
			throw failure("read the realm roles of user " + keycloakId, e);
		}
		for (RoleRepresentation role : roles) {
			if (roleName.equals(role.getName())) {
				return true;
			}
		}
		return false;
	}

	@Override
	public String createUser(String username, String email, String firstName, String lastName) {
		UserRepresentation user = new UserRepresentation();
		user.setUsername(username);
		user.setEmail(email);
		user.setFirstName(firstName);
		user.setLastName(lastName);
		user.setEnabled(true);
		// No password is ever sent: at the first login Keycloak makes the user set one
		user.setRequiredActions(List.of(UPDATE_PASSWORD));

		String step = "create user " + username;
		Response response;
		try {
			response = keycloak.realm(realm).users().create(user);
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
		// create() hands back every status without throwing, so the answer is read here; closing frees the connection
		try (response) {
			int status = response.getStatus();
			if (status == 201) {
				// The new id is the last part of the Location header: …/users/<id>
				return CreatedResponseUtil.getCreatedId(response);
			}
			throw answerFailure(step, response);
		}
	}

	@Override
	public void updateUser(String keycloakId, String email, String firstName, String lastName) {
		// Only these three are sent; Keycloak keeps every field that is left out
		UserRepresentation changes = new UserRepresentation();
		changes.setEmail(email);
		changes.setFirstName(firstName);
		changes.setLastName(lastName);

		String step = "update user " + keycloakId;
		try {
			keycloak.realm(realm).users().get(keycloakId).update(changes);
		} catch (WebApplicationException e) {
			// Keycloak answered, with an error status; unlike create(), update() throws instead of returning it
			throw answerFailure(step, e.getResponse());
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	@Override
	public void setEnabled(String keycloakId, boolean enabled) {
		// Only the flag is sent; Keycloak keeps every field that is left out
		UserRepresentation changes = new UserRepresentation();
		changes.setEnabled(enabled);

		String step = "set enabled=" + enabled + " for user " + keycloakId;
		try {
			keycloak.realm(realm).users().get(keycloakId).update(changes);
		} catch (WebApplicationException e) {
			throw answerFailure(step, e.getResponse());
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	@Override
	public void sendUpdatePasswordEmail(String keycloakId) {
		String step = "send the update-password email to user " + keycloakId;
		try {
			// Keycloak sends the email; the user sets the password on Keycloak's own page, never through us
			keycloak.realm(realm).users().get(keycloakId).executeActionsEmail(List.of(UPDATE_PASSWORD));
		} catch (WebApplicationException e) {
			throw answerFailure(step, e.getResponse());
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	/** Keycloak's error answer as an exception: 409 conflict, 400 refused value, anything else a failure. */
	private KeycloakException answerFailure(String step, Response response) {
		int status = response.getStatus();
		JsonNode body = readJson(response);
		if (status == 409) {
			return new KeycloakConflictException(prefix(step), errorMessage(body, status));
		}
		if (status == 400) {
			return new KeycloakRejectedException(prefix(step), fieldErrors(body));
		}
		return new KeycloakException(prefix(step), errorMessage(body, status), null);
	}

	@Override
	public void assignRealmRoles(String keycloakId, List<String> roleNames) {
		String step = "assign realm roles " + String.join(", ", roleNames) + " to user " + keycloakId;
		RoleScopeResource userRealmRoles = keycloak.realm(realm).users().get(keycloakId).roles().realmLevel();

		// This account may not read a role by its name, but it may list the roles this user can still get
		List<RoleRepresentation> available = readRoles(step, userRealmRoles, true);

		List<RoleRepresentation> toAdd = new ArrayList<>();
		List<String> missing = new ArrayList<>();
		for (String name : roleNames) {
			RoleRepresentation role = findByName(available, name);
			if (role == null) {
				missing.add(name);
			} else {
				toAdd.add(role);
			}
		}
		if (!missing.isEmpty()) {
			// A role missing from "available" may simply be one the user already has
			List<RoleRepresentation> held = readRoles(step, userRealmRoles, false);
			List<String> reallyMissing = new ArrayList<>();
			for (String name : missing) {
				if (findByName(held, name) == null) {
					reallyMissing.add(name);
				}
			}
			if (!reallyMissing.isEmpty()) {
				throw new KeycloakException(prefix(step), "Keycloak has no realm role " + String.join(", ", reallyMissing),
						null);
			}
		}
		if (toAdd.isEmpty()) {
			// Every role was already there
			return;
		}

		try {
			userRealmRoles.add(toAdd);
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	@Override
	public void removeRealmRoles(String keycloakId, List<String> roleNames) {
		String step = "remove realm roles " + String.join(", ", roleNames) + " from user " + keycloakId;
		RoleScopeResource userRealmRoles = keycloak.realm(realm).users().get(keycloakId).roles().realmLevel();
		// A role must be named by its full description, which this account can read from the user's own roles
		List<RoleRepresentation> held = readRoles(step, userRealmRoles, false);

		List<RoleRepresentation> toRemove = new ArrayList<>();
		for (String name : roleNames) {
			RoleRepresentation role = findByName(held, name);
			// A role the user doesn't have is already removed
			if (role != null) {
				toRemove.add(role);
			}
		}
		if (toRemove.isEmpty()) {
			return;
		}
		try {
			userRealmRoles.remove(toRemove);
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	/** The user's realm roles: the ones they can still get (available) or the ones they have. */
	private List<RoleRepresentation> readRoles(String step, RoleScopeResource userRealmRoles, boolean available) {
		try {
			if (available) {
				return userRealmRoles.listAvailable();
			}
			return userRealmRoles.listAll();
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	@Override
	public void deleteUser(String keycloakId) {
		String step = "delete user " + keycloakId;
		Response response;
		try {
			response = keycloak.realm(realm).users().delete(keycloakId);
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
		// delete() hands back every status without throwing, like create()
		try (response) {
			int status = response.getStatus();
			if (status == 204) {
				return;
			}
			if (status == 404) {
				// Already gone, which is what deleting it is for
				return;
			}
			throw new KeycloakException(prefix(step), errorMessage(readJson(response), status), null);
		}
	}

	@Override
	public KeycloakRole createRealmRole(String name, Map<String, String> attributes) {
		RoleRepresentation role = new RoleRepresentation();
		role.setName(name);
		role.setAttributes(toKeycloakAttributes(attributes));

		String step = "create realm role " + name;
		try {
			keycloak.realm(realm).roles().create(role);
		} catch (WebApplicationException e) {
			throw answerFailure(step, e.getResponse());
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
		// Keycloak answers with no body, so the new role (and its id) is read back by name
		Optional<KeycloakRole> created = findRealmRoleByName(name);
		if (created.isEmpty()) {
			throw new KeycloakException(prefix(step), "the new role could not be read back", null);
		}
		return created.get();
	}

	@Override
	public Optional<KeycloakRole> findRealmRoleById(String id) {
		RoleRepresentation role;
		try {
			role = keycloak.realm(realm).rolesById().getRole(id);
		} catch (NotFoundException e) {
			return Optional.empty();
		} catch (RuntimeException e) {
			throw failure("find realm role " + id, e);
		}
		// Ids are shared by realm and client roles; a client role (e.g. a menu) is not what was asked for
		if (Boolean.TRUE.equals(role.getClientRole())) {
			return Optional.empty();
		}
		return Optional.of(toKeycloakRole(role));
	}

	@Override
	public Optional<KeycloakRole> findRealmRoleByName(String name) {
		try {
			RoleRepresentation role = keycloak.realm(realm).roles().get(name).toRepresentation();
			return Optional.of(toKeycloakRole(role));
		} catch (NotFoundException e) {
			return Optional.empty();
		} catch (RuntimeException e) {
			throw failure("find realm role " + name, e);
		}
	}

	@Override
	public List<KeycloakRole> listRealmRoles() {
		List<RoleRepresentation> roles;
		try {
			// false = full representation; the brief one Keycloak sends by default has no attributes
			roles = keycloak.realm(realm).roles().list(false);
		} catch (RuntimeException e) {
			throw failure("list realm roles", e);
		}
		return toKeycloakRoles(roles);
	}

	@Override
	public void updateRealmRoleAttributes(String id, Map<String, String> attributes) {
		updateRoleAttributes("update the attributes of realm role " + id, id, attributes);
	}

	@Override
	public void deleteRealmRole(String id) {
		deleteRole("delete realm role " + id, id);
	}

	@Override
	public KeycloakRole createClientRole(String name, Map<String, String> attributes) {
		RoleRepresentation role = new RoleRepresentation();
		role.setName(name);
		role.setAttributes(toKeycloakAttributes(attributes));

		String step = "create client role " + name;
		RolesResource clientRoles = ownClientRoles(step);
		try {
			clientRoles.create(role);
		} catch (WebApplicationException e) {
			throw answerFailure(step, e.getResponse());
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
		// Keycloak answers with no body, so the new role (and its id) is read back by name
		RoleRepresentation created;
		try {
			created = clientRoles.get(name).toRepresentation();
		} catch (RuntimeException e) {
			throw failure(step + " (read it back)", e);
		}
		return toKeycloakRole(created);
	}

	@Override
	public Optional<KeycloakRole> findClientRoleById(String id) {
		String step = "find client role " + id;
		RoleRepresentation role;
		try {
			role = keycloak.realm(realm).rolesById().getRole(id);
		} catch (NotFoundException e) {
			return Optional.empty();
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
		// Ids are shared by realm roles and every client's roles; only a role of this service's client counts
		if (!Boolean.TRUE.equals(role.getClientRole())) {
			return Optional.empty();
		}
		if (!ownClientUuid(step).equals(role.getContainerId())) {
			return Optional.empty();
		}
		return Optional.of(toKeycloakRole(role));
	}

	@Override
	public List<KeycloakRole> listClientRoles() {
		String step = "list client roles";
		RolesResource clientRoles = ownClientRoles(step);
		List<RoleRepresentation> roles;
		try {
			// false = full representation; the brief one has no attributes
			roles = clientRoles.list(false);
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
		return toKeycloakRoles(roles);
	}

	@Override
	public void updateClientRoleAttributes(String id, Map<String, String> attributes) {
		updateRoleAttributes("update the attributes of client role " + id, id, attributes);
	}

	@Override
	public void deleteClientRole(String id) {
		deleteRole("delete client role " + id, id);
	}

	@Override
	public List<String> listCompositeClientRoleIds(String realmRoleId) {
		String step = "list the client roles inside realm role " + realmRoleId;
		String clientUuid = ownClientUuid(step);
		Set<RoleRepresentation> roles;
		try {
			// Keycloak sends these without attributes, and this call has no option for the full form
			roles = keycloak.realm(realm).rolesById().getClientRoleComposites(realmRoleId, clientUuid);
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
		List<String> ids = new ArrayList<>();
		for (RoleRepresentation role : roles) {
			ids.add(role.getId());
		}
		return ids;
	}

	@Override
	public void addComposites(String realmRoleId, List<String> clientRoleIds) {
		String step = "add client roles " + String.join(", ", clientRoleIds) + " to realm role " + realmRoleId;
		try {
			keycloak.realm(realm).rolesById().addComposites(realmRoleId, rolesWithIds(clientRoleIds));
		} catch (WebApplicationException e) {
			throw answerFailure(step, e.getResponse());
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	@Override
	public void removeComposites(String realmRoleId, List<String> clientRoleIds) {
		String step = "remove client roles " + String.join(", ", clientRoleIds) + " from realm role " + realmRoleId;
		try {
			keycloak.realm(realm).rolesById().deleteComposites(realmRoleId, rolesWithIds(clientRoleIds));
		} catch (WebApplicationException e) {
			throw answerFailure(step, e.getResponse());
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	@Override
	public Optional<KeycloakUser> findUserById(String keycloakId) {
		try {
			UserRepresentation user = keycloak.realm(realm).users().get(keycloakId).toRepresentation();
			return Optional.of(toKeycloakUser(user));
		} catch (NotFoundException e) {
			return Optional.empty();
		} catch (RuntimeException e) {
			throw failure("find user " + keycloakId, e);
		}
	}

	@Override
	public List<KeycloakUser> listUsersWithAttribute(String name, String value) {
		String step = "list users with " + name + "=" + value;
		// Keycloak's attribute query: exact match on the value
		String query = name + ":" + value;
		List<KeycloakUser> result = new ArrayList<>();
		int first = 0;
		while (true) {
			List<UserRepresentation> page;
			try {
				// null = enabled and disabled users alike; false = full representation, with attributes
				page = keycloak.realm(realm).users().searchByAttributes(first, PAGE_SIZE, null, false, query);
			} catch (RuntimeException e) {
				throw failure(step, e);
			}
			for (UserRepresentation user : page) {
				result.add(toKeycloakUser(user));
			}
			// A page that isn't full is the last one
			if (page.size() < PAGE_SIZE) {
				return result;
			}
			first = first + PAGE_SIZE;
		}
	}

	@Override
	public List<String> listUserIdsWithRealmRole(String roleName) {
		String step = "list the users of realm role " + roleName;
		List<String> ids = new ArrayList<>();
		int first = 0;
		while (true) {
			List<UserRepresentation> page;
			try {
				// true = brief representation: only the ids are needed
				page = keycloak.realm(realm).roles().get(roleName).getUserMembers(true, first, PAGE_SIZE);
			} catch (RuntimeException e) {
				throw failure(step, e);
			}
			for (UserRepresentation user : page) {
				ids.add(user.getId());
			}
			if (page.size() < PAGE_SIZE) {
				return ids;
			}
			first = first + PAGE_SIZE;
		}
	}

	@Override
	public List<String> listRealmRoleNames(String keycloakId) {
		String step = "list the realm roles of user " + keycloakId;
		RoleScopeResource userRealmRoles = keycloak.realm(realm).users().get(keycloakId).roles().realmLevel();
		List<String> names = new ArrayList<>();
		for (RoleRepresentation role : readRoles(step, userRealmRoles, false)) {
			names.add(role.getName());
		}
		return names;
	}

	@Override
	public void setUserAttributes(String keycloakId, Map<String, String> attributes) {
		String step = "set attributes " + String.join(", ", attributes.keySet()) + " on user " + keycloakId;
		try {
			// Keycloak replaces the user's whole attribute set with the one sent, so the user is read first and
			// sent back with only these attributes changed
			UserRepresentation user = keycloak.realm(realm).users().get(keycloakId).toRepresentation();
			Map<String, List<String>> all = new LinkedHashMap<>();
			if (user.getAttributes() != null) {
				all.putAll(user.getAttributes());
			}
			all.putAll(toKeycloakAttributes(attributes));
			user.setAttributes(all);
			keycloak.realm(realm).users().get(keycloakId).update(user);
		} catch (WebApplicationException e) {
			throw answerFailure(step, e.getResponse());
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	@Override
	public void logoutUser(String keycloakId) {
		String step = "log out user " + keycloakId;
		try {
			keycloak.realm(realm).users().get(keycloakId).logout();
		} catch (WebApplicationException e) {
			throw answerFailure(step, e.getResponse());
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	private KeycloakUser toKeycloakUser(UserRepresentation user) {
		Map<String, String> attributes = new LinkedHashMap<>();
		if (user.getAttributes() != null) {
			for (Map.Entry<String, List<String>> attribute : user.getAttributes().entrySet()) {
				List<String> values = attribute.getValue();
				// One value per attribute, as for roles; an attribute with none is left out
				if (values != null && !values.isEmpty()) {
					attributes.put(attribute.getKey(), values.get(0));
				}
			}
		}
		boolean enabled = Boolean.TRUE.equals(user.isEnabled());
		return new KeycloakUser(user.getId(), user.getUsername(), user.getEmail(), user.getFirstName(),
				user.getLastName(), enabled, user.getCreatedTimestamp(), attributes);
	}

	/** Realm and client roles alike: the whole role is read and sent back with only the attributes changed. */
	private void updateRoleAttributes(String step, String id, Map<String, String> attributes) {
		try {
			// Sending the whole role keeps its description (a realm role's is written by the gateway sync)
			RoleRepresentation role = keycloak.realm(realm).rolesById().getRole(id);
			role.setAttributes(toKeycloakAttributes(attributes));
			keycloak.realm(realm).rolesById().updateRole(id, role);
		} catch (WebApplicationException e) {
			throw answerFailure(step, e.getResponse());
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	/** Realm and client roles alike; Keycloak also takes the role out of every user and composite that has it. */
	private void deleteRole(String step, String id) {
		try {
			keycloak.realm(realm).rolesById().deleteRole(id);
		} catch (NotFoundException e) {
			// Already gone, which is what deleting it is for
			return;
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
	}

	/** Keycloak finds a composite by its id alone, so the rest of each role is left empty. */
	private List<RoleRepresentation> rolesWithIds(List<String> ids) {
		List<RoleRepresentation> roles = new ArrayList<>();
		for (String id : ids) {
			RoleRepresentation role = new RoleRepresentation();
			role.setId(id);
			roles.add(role);
		}
		return roles;
	}

	private RolesResource ownClientRoles(String step) {
		return keycloak.realm(realm).clients().get(ownClientUuid(step)).roles();
	}

	/**
	 * Keycloak's internal id of this service's own client, which holds the client roles. Looked up on first use
	 * and then kept: it never changes while the client exists.
	 */
	private synchronized String ownClientUuid(String step) {
		if (ownClientUuid != null) {
			return ownClientUuid;
		}
		List<ClientRepresentation> found;
		try {
			found = keycloak.realm(realm).clients().findByClientId(clientId);
		} catch (RuntimeException e) {
			throw failure(step, e);
		}
		if (found.isEmpty()) {
			throw new KeycloakException(prefix(step), "Keycloak has no client " + clientId, null);
		}
		ownClientUuid = found.get(0).getId();
		return ownClientUuid;
	}

	private List<KeycloakRole> toKeycloakRoles(List<RoleRepresentation> roles) {
		List<KeycloakRole> result = new ArrayList<>();
		for (RoleRepresentation role : roles) {
			result.add(toKeycloakRole(role));
		}
		return result;
	}

	private KeycloakRole toKeycloakRole(RoleRepresentation role) {
		Map<String, String> attributes = new LinkedHashMap<>();
		if (role.getAttributes() != null) {
			for (Map.Entry<String, List<String>> attribute : role.getAttributes().entrySet()) {
				List<String> values = attribute.getValue();
				// This service writes one value per attribute; an attribute with none is left out
				if (values != null && !values.isEmpty()) {
					attributes.put(attribute.getKey(), values.get(0));
				}
			}
		}
		return new KeycloakRole(role.getId(), role.getName(), attributes);
	}

	private Map<String, List<String>> toKeycloakAttributes(Map<String, String> attributes) {
		Map<String, List<String>> result = new LinkedHashMap<>();
		for (Map.Entry<String, String> attribute : attributes.entrySet()) {
			result.put(attribute.getKey(), List.of(attribute.getValue()));
		}
		return result;
	}

	private RoleRepresentation findByName(List<RoleRepresentation> roles, String name) {
		for (RoleRepresentation role : roles) {
			if (name.equals(role.getName())) {
				return role;
			}
		}
		return null;
	}

	/** Keycloak's 400 comes as one {field, errorMessage} or as {errors: [ … ]}; each becomes "field errorMessage". */
	private String fieldErrors(JsonNode body) {
		List<String> parts = new ArrayList<>();
		if (body != null && body.has("errors")) {
			for (JsonNode error : body.get("errors")) {
				parts.add(fieldError(error));
			}
		} else if (body != null && body.has("field")) {
			parts.add(fieldError(body));
		}
		if (parts.isEmpty()) {
			return errorMessage(body, 400);
		}
		return String.join("; ", parts);
	}

	private String fieldError(JsonNode error) {
		return error.path("field").asText() + " " + error.path("errorMessage").asText();
	}

	/**
	 * Keycloak's own text, from "errorMessage" (e.g. "User exists with same username") or "error" (e.g. "Invalid
	 * json representation …"); just the status when there is neither.
	 */
	private String errorMessage(JsonNode body, int status) {
		String message = textField(body, "errorMessage");
		if (message != null) {
			return message;
		}
		message = textField(body, "error");
		if (message != null) {
			return message;
		}
		return "HTTP " + status;
	}

	/** The field's text; null when the body or the field is missing, not text, or blank. */
	private String textField(JsonNode body, String name) {
		if (body == null) {
			return null;
		}
		JsonNode field = body.get(name);
		if (field == null || !field.isTextual() || field.asText().isBlank()) {
			return null;
		}
		return field.asText();
	}

	/** Null when the body is empty or not JSON. */
	private JsonNode readJson(Response response) {
		if (!response.hasEntity()) {
			return null;
		}
		String text = response.readEntity(String.class);
		if (text == null || text.isBlank()) {
			return null;
		}
		try {
			return objectMapper.readTree(text);
		} catch (IOException notJson) {
			return null;
		}
	}

	private String prefix(String step) {
		return "Keycloak at " + baseUrl + ": could not " + step + ": ";
	}

	private KeycloakException failure(String step, RuntimeException e) {
		return new KeycloakException(prefix(step), rootMessage(e), e);
	}

	/** The innermost cause says what really happened, e.g. "Connection refused" or "Read timed out". */
	private String rootMessage(Throwable e) {
		Throwable root = e;
		while (root.getCause() != null) {
			root = root.getCause();
		}
		if (root.getMessage() == null) {
			return root.getClass().getSimpleName();
		}
		return root.getMessage();
	}

	private ResteasyClient httpClient(Duration timeout) {
		ResteasyClientBuilder builder = (ResteasyClientBuilder) ClientBuilder.newBuilder();
		builder.connectTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
		builder.readTimeout(timeout.toMillis(), TimeUnit.MILLISECONDS);
		// Keycloak's own JSON setup: skips fields it does not know when reading (Keycloak 26.5 sends some the
		// 26.0 library lacks) and leaves empty fields out when writing (26.5 refuses some the library has)
		builder.register(new JacksonProvider());
		return builder.build();
	}
}
