package org.openphc.cce.admin.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.KeycloakBuilder;
import org.keycloak.admin.client.resource.RoleResource;
import org.keycloak.representations.idm.RoleRepresentation;
import org.openphc.cce.admin.config.KeycloakProperties;
import org.openphc.cce.admin.support.KeycloakTestContainer;

/** The client role and composite calls of the client against a real Keycloak. */
class KeycloakClientClientRolesTest {

	private final KeycloakProperties properties = new KeycloakProperties(KeycloakTestContainer.baseUrl(),
			KeycloakTestContainer.REALM, KeycloakTestContainer.CLIENT_ID, KeycloakTestContainer.CLIENT_SECRET);
	private final KeycloakAdminClient client = new KeycloakAdminClient(properties);
	// Keycloak's own library logged in as our service account, used to act like the gateway and to look behind
	// the client
	private final Keycloak adminLibrary = KeycloakBuilder.builder()
			.serverUrl(properties.baseUrl())
			.realm(properties.realm())
			.grantType(OAuth2Constants.CLIENT_CREDENTIALS)
			.clientId(properties.clientId())
			.clientSecret(properties.clientSecret())
			.build();

	// JUnit makes a new test object for every test, so each one closes its own connection
	@AfterEach
	void closeAdminLibrary() {
		adminLibrary.close();
	}

	@Test
	void createdClientRoleIsFoundByIdAndInTheList() {
		KeycloakRole created = client.createClientRole(newName(), Map.of("label", "Compliance", "type", "NAV"));

		assertThat(created.attributes()).containsEntry("label", "Compliance").containsEntry("type", "NAV");
		assertThat(client.findClientRoleById(created.id())).contains(created);
		assertThat(client.listClientRoles()).contains(created);
	}

	@Test
	void clientRoleIsOnOurOwnClient() {
		KeycloakRole created = client.createClientRole(newName(), Map.of("label", "Compliance"));

		RoleRepresentation saved = adminLibrary.realm(KeycloakTestContainer.REALM).rolesById().getRole(created.id());
		assertThat(saved.getClientRole()).isTrue();
		assertThat(saved.getContainerId()).isEqualTo(ownClientUuid());
	}

	@Test
	void sameNameTwiceIsAConflict() {
		String name = newName();
		client.createClientRole(name, Map.of("label", "Compliance"));

		assertThatThrownBy(() -> client.createClientRole(name, Map.of("label", "Compliance")))
				.isInstanceOf(KeycloakConflictException.class);
	}

	@Test
	void otherRolesAreNotOurClientRoles() {
		KeycloakRole realmRole = client.createRealmRole(newName(), Map.of("cceAdmin", "true"));
		// A role of another client that is always there: realm-management's view-users
		String viewUsersId = realmManagementRole("view-users").getId();

		assertThat(client.findClientRoleById(realmRole.id())).isEmpty();
		assertThat(client.findClientRoleById(viewUsersId)).isEmpty();
		assertThat(client.findClientRoleById(UUID.randomUUID().toString())).isEmpty();
		assertThat(client.listClientRoles()).extracting(KeycloakRole::id).doesNotContain(realmRole.id(), viewUsersId);
	}

	@Test
	void updateReplacesAttributesOnly() {
		KeycloakRole role = client.createClientRole(newName(), Map.of("label", "Old", "icon", "BoltIcon"));

		client.updateClientRoleAttributes(role.id(), Map.of("label", "New"));

		Optional<KeycloakRole> updated = client.findClientRoleById(role.id());
		assertThat(updated).isPresent();
		assertThat(updated.get().name()).isEqualTo(role.name());
		assertThat(updated.get().attributes()).isEqualTo(Map.of("label", "New"));
	}

	@Test
	void deleteRemovesTheRoleAndASecondDeleteIsFine() {
		KeycloakRole role = client.createClientRole(newName(), Map.of("label", "Compliance"));

		client.deleteClientRole(role.id());

		assertThat(client.findClientRoleById(role.id())).isEmpty();
		assertThatCode(() -> client.deleteClientRole(role.id())).doesNotThrowAnyException();
	}

	@Test
	void compositesAreAddedListedAndRemoved() {
		KeycloakRole realmRole = client.createRealmRole(newName(), Map.of("cceAdmin", "true"));
		KeycloakRole first = client.createClientRole(newName(), Map.of("label", "First"));
		KeycloakRole second = client.createClientRole(newName(), Map.of("label", "Second"));

		client.addComposites(realmRole.id(), List.of(first.id(), second.id()));
		assertThat(client.listCompositeClientRoleIds(realmRole.id())).containsExactlyInAnyOrder(first.id(), second.id());

		client.removeComposites(realmRole.id(), List.of(first.id()));
		assertThat(client.listCompositeClientRoleIds(realmRole.id())).containsExactly(second.id());
	}

	@Test
	void addingOneAlreadyThereAndRemovingOneNotThereAreFine() {
		KeycloakRole realmRole = client.createRealmRole(newName(), Map.of("cceAdmin", "true"));
		KeycloakRole inside = client.createClientRole(newName(), Map.of("label", "Inside"));
		KeycloakRole outside = client.createClientRole(newName(), Map.of("label", "Outside"));
		client.addComposites(realmRole.id(), List.of(inside.id()));

		assertThatCode(() -> client.addComposites(realmRole.id(), List.of(inside.id()))).doesNotThrowAnyException();
		assertThatCode(() -> client.removeComposites(realmRole.id(), List.of(outside.id())))
				.doesNotThrowAnyException();
		assertThat(client.listCompositeClientRoleIds(realmRole.id())).containsExactly(inside.id());
	}

	@Test
	void newRealmRoleHasNoClientRoles() {
		KeycloakRole realmRole = client.createRealmRole(newName(), Map.of("cceAdmin", "true"));

		assertThat(client.listCompositeClientRoleIds(realmRole.id())).isEmpty();
	}

	@Test
	void deletedClientRoleLeavesTheRealmRole() {
		KeycloakRole realmRole = client.createRealmRole(newName(), Map.of("cceAdmin", "true"));
		KeycloakRole kept = client.createClientRole(newName(), Map.of("label", "Kept"));
		KeycloakRole deleted = client.createClientRole(newName(), Map.of("label", "Deleted"));
		client.addComposites(realmRole.id(), List.of(kept.id(), deleted.id()));

		client.deleteClientRole(deleted.id());

		assertThat(client.listCompositeClientRoleIds(realmRole.id())).containsExactly(kept.id());
	}

	@Test
	void gatewaySyncKeepsTheComposites() {
		KeycloakRole realmRole = client.createRealmRole(newName(), Map.of("cceAdmin", "true"));
		KeycloakRole menu = client.createClientRole(newName(), Map.of("label", "Compliance"));
		client.addComposites(realmRole.id(), List.of(menu.id()));

		// What gateway-service's KeycloakAdminServiceImpl.createOrUpdateRealmRole does for a role that exists:
		// read the whole role, change the description, send the whole role back
		RoleResource resource = adminLibrary.realm(KeycloakTestContainer.REALM).roles().get(realmRole.name());
		RoleRepresentation existing = resource.toRepresentation();
		existing.setDescription("GET /admin/v1/me/**");
		resource.update(existing);

		assertThat(client.listCompositeClientRoleIds(realmRole.id())).containsExactly(menu.id());
		assertThat(client.findRealmRoleById(realmRole.id())).contains(realmRole);
	}

	private String ownClientUuid() {
		return adminLibrary.realm(KeycloakTestContainer.REALM).clients()
				.findByClientId(KeycloakTestContainer.CLIENT_ID).get(0).getId();
	}

	private RoleRepresentation realmManagementRole(String roleName) {
		String realmManagementId = adminLibrary.realm(KeycloakTestContainer.REALM).clients()
				.findByClientId("realm-management").get(0).getId();
		return adminLibrary.realm(KeycloakTestContainer.REALM).clients().get(realmManagementId).roles()
				.get(roleName).toRepresentation();
	}

	private String newName() {
		return "test-" + UUID.randomUUID().toString().substring(0, 8);
	}
}
