package org.openphc.cce.admin.support;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.service.RoleCatalog;

/**
 * Realm roles and user → role links for tests that replace KeycloakClient with a Mockito mock. Kept in memory;
 * the mock's role reads answer from them, and its assign/remove calls change them, as Keycloak would. As in the
 * real realm, every user also holds default-roles-cce, which is not one of this service's roles.
 */
public class FakeKeycloakRoles {

	public static final String DEFAULT_ROLES = "default-roles-cce";

	private final Map<String, KeycloakRole> rolesByName = new LinkedHashMap<>();
	// Keycloak user id → the names of the realm roles it holds
	private final Map<String, Set<String>> namesByUser = new HashMap<>();

	/** Installs the answers on the mock; call it in @BeforeEach, as the mock is reset after each test. */
	public FakeKeycloakRoles(KeycloakClient keycloakClient) {
		addRealmRole(DEFAULT_ROLES, new HashMap<>());
		when(keycloakClient.listRealmRoles()).thenAnswer(call -> allRoles());
		when(keycloakClient.findRealmRoleById(anyString())).thenAnswer(call -> byId(call.getArgument(0)));
		when(keycloakClient.findRealmRoleByName(anyString())).thenAnswer(call -> byName(call.getArgument(0)));
		when(keycloakClient.listRealmRoleNames(anyString())).thenAnswer(call -> namesOf(call.getArgument(0)));
		when(keycloakClient.listUserIdsWithRealmRole(anyString()))
				.thenAnswer(call -> holdersOf(call.getArgument(0)));
		doAnswer(call -> giveAll(call.getArgument(0), call.getArgument(1))).when(keycloakClient)
				.assignRealmRoles(anyString(), anyList());
		doAnswer(call -> takeAll(call.getArgument(0), call.getArgument(1))).when(keycloakClient)
				.removeRealmRoles(anyString(), anyList());
	}

	/** Adds a role of this service (marked cceAdmin=true); returns its id. */
	public synchronized UUID addRole(String name, String displayName) {
		Instant now = Instant.now();
		return addRealmRole(name, RoleCatalog.attributes(displayName, null, false, now, now));
	}

	/** Adds a realm role that is not this service's, such as a gateway capability role; returns its id. */
	public synchronized UUID addForeignRole(String name) {
		return addRealmRole(name, new HashMap<>());
	}

	/** Gives this Keycloak user the named realm role. */
	public synchronized void give(String keycloakId, String roleName) {
		heldBy(keycloakId).add(roleName);
	}

	/** The names of the realm roles this user holds, A to Z, default-roles-cce left out. */
	public synchronized List<String> roleNamesOf(String keycloakId) {
		List<String> names = new ArrayList<>();
		for (String name : heldBy(keycloakId)) {
			if (!DEFAULT_ROLES.equals(name)) {
				names.add(name);
			}
		}
		Collections.sort(names);
		return names;
	}

	/**
	 * Like verifyNoMoreInteractions, but the role reads are allowed: fails only on a write to Keycloak the test
	 * did not verify itself.
	 */
	public static void verifyNoOtherWrites(KeycloakClient keycloakClient) {
		// atLeast(0) marks every read as checked, however many there were
		verify(keycloakClient, atLeast(0)).listRealmRoles();
		verify(keycloakClient, atLeast(0)).findRealmRoleById(anyString());
		verify(keycloakClient, atLeast(0)).findRealmRoleByName(anyString());
		verify(keycloakClient, atLeast(0)).listRealmRoleNames(anyString());
		verify(keycloakClient, atLeast(0)).listUserIdsWithRealmRole(anyString());
		verifyNoMoreInteractions(keycloakClient);
	}

	private UUID addRealmRole(String name, Map<String, String> attributes) {
		UUID id = UUID.randomUUID();
		rolesByName.put(name, new KeycloakRole(id.toString(), name, attributes));
		return id;
	}

	private synchronized List<KeycloakRole> allRoles() {
		return new ArrayList<>(rolesByName.values());
	}

	private synchronized Optional<KeycloakRole> byId(String id) {
		for (KeycloakRole role : rolesByName.values()) {
			if (role.id().equals(id)) {
				return Optional.of(role);
			}
		}
		return Optional.empty();
	}

	private synchronized Optional<KeycloakRole> byName(String name) {
		return Optional.ofNullable(rolesByName.get(name));
	}

	/** What Keycloak gives for a user's realm roles: every role held, default-roles-cce included. */
	private synchronized List<String> namesOf(String keycloakId) {
		List<String> names = new ArrayList<>(heldBy(keycloakId));
		names.add(DEFAULT_ROLES);
		return names;
	}

	private synchronized List<String> holdersOf(String roleName) {
		List<String> holders = new ArrayList<>();
		for (Map.Entry<String, Set<String>> entry : namesByUser.entrySet()) {
			if (entry.getValue().contains(roleName)) {
				holders.add(entry.getKey());
			}
		}
		return holders;
	}

	private synchronized Void giveAll(String keycloakId, List<String> roleNames) {
		heldBy(keycloakId).addAll(roleNames);
		return null;
	}

	private synchronized Void takeAll(String keycloakId, List<String> roleNames) {
		heldBy(keycloakId).removeAll(roleNames);
		return null;
	}

	/** This user's held role names, default-roles-cce not stored (namesOf adds it). */
	private Set<String> heldBy(String keycloakId) {
		Set<String> held = namesByUser.get(keycloakId);
		if (held == null) {
			held = new HashSet<>();
			namesByUser.put(keycloakId, held);
		}
		return held;
	}
}
