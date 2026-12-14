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

/** The realm role calls of the client against a real Keycloak. */
class KeycloakClientRealmRolesTest {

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
	void createdRoleIsFoundByIdByNameAndInTheList() {
		String name = newRoleName();

		KeycloakRole created = client.createRealmRole(name, Map.of("cceAdmin", "true", "displayName", "Nurse"));

		assertThat(created.name()).isEqualTo(name);
		assertThat(created.attributes()).containsEntry("cceAdmin", "true").containsEntry("displayName", "Nurse");
		assertThat(client.findRealmRoleById(created.id())).contains(created);
		assertThat(client.findRealmRoleByName(name)).contains(created);
		assertThat(client.listRealmRoles()).contains(created);
	}

	@Test
	void listHasOtherRealmRolesToo() {
		List<String> names = client.listRealmRoles().stream().map(KeycloakRole::name).toList();

		// From the realm file, and Keycloak's own default role
		assertThat(names).contains("SUPER_ADMIN", "default-roles-cce");
	}

	@Test
	void sameNameTwiceIsAConflict() {
		String name = newRoleName();
		client.createRealmRole(name, Map.of("cceAdmin", "true"));

		assertThatThrownBy(() -> client.createRealmRole(name, Map.of("cceAdmin", "true")))
				.isInstanceOf(KeycloakConflictException.class);
	}

	@Test
	void unknownRoleIsEmpty() {
		assertThat(client.findRealmRoleById(UUID.randomUUID().toString())).isEmpty();
		assertThat(client.findRealmRoleByName(newRoleName())).isEmpty();
	}

	@Test
	void clientRoleIdIsNotARealmRole() {
		String superAdminId = roleResource("SUPER_ADMIN").toRepresentation().getId();
		// A client role that is always there: realm-management's view-users
		String viewUsersId = realmManagementRole("view-users").getId();

		assertThat(client.findRealmRoleById(superAdminId)).isPresent();
		assertThat(client.findRealmRoleById(viewUsersId)).isEmpty();
	}

	@Test
	void updateReplacesAttributesOnly() {
		KeycloakRole role = client.createRealmRole(newRoleName(), Map.of("displayName", "Old", "isSystem", "false"));

		client.updateRealmRoleAttributes(role.id(), Map.of("displayName", "New"));

		Optional<KeycloakRole> updated = client.findRealmRoleById(role.id());
		assertThat(updated).isPresent();
		assertThat(updated.get().name()).isEqualTo(role.name());
		// Replaced, not merged: isSystem is gone
		assertThat(updated.get().attributes()).isEqualTo(Map.of("displayName", "New"));
	}

	@Test
	void updateKeepsTheDescription() {
		KeycloakRole role = client.createRealmRole(newRoleName(), Map.of("displayName", "Old"));
		setDescriptionLikeTheGateway(role.name(), "Written by the gateway sync");

		client.updateRealmRoleAttributes(role.id(), Map.of("displayName", "New"));

		RoleRepresentation saved = roleResource(role.name()).toRepresentation();
		assertThat(saved.getDescription()).isEqualTo("Written by the gateway sync");
	}

	@Test
	void gatewaySyncKeepsOurAttributes() {
		KeycloakRole role = client.createRealmRole(newRoleName(),
				Map.of("cceAdmin", "true", "displayName", "Nurse", "description", "Ward nurses", "isSystem", "false"));

		setDescriptionLikeTheGateway(role.name(), "GET /admin/v1/me/**");

		assertThat(client.findRealmRoleById(role.id())).contains(role);
	}

	@Test
	void deleteRemovesTheRoleAndASecondDeleteIsFine() {
		KeycloakRole role = client.createRealmRole(newRoleName(), Map.of("cceAdmin", "true"));

		client.deleteRealmRole(role.id());

		assertThat(client.findRealmRoleById(role.id())).isEmpty();
		assertThatCode(() -> client.deleteRealmRole(role.id())).doesNotThrowAnyException();
	}

	// What gateway-service's KeycloakAdminServiceImpl.createOrUpdateRealmRole does for a role that exists:
	// read the whole role, change the description, send the whole role back
	private void setDescriptionLikeTheGateway(String roleName, String description) {
		RoleResource resource = roleResource(roleName);
		RoleRepresentation existing = resource.toRepresentation();
		existing.setDescription(description);
		resource.update(existing);
	}

	private RoleResource roleResource(String roleName) {
		return adminLibrary.realm(KeycloakTestContainer.REALM).roles().get(roleName);
	}

	private RoleRepresentation realmManagementRole(String roleName) {
		String realmManagementId = adminLibrary.realm(KeycloakTestContainer.REALM).clients()
				.findByClientId("realm-management").get(0).getId();
		return adminLibrary.realm(KeycloakTestContainer.REALM).clients().get(realmManagementId).roles()
				.get(roleName).toRepresentation();
	}

	private String newRoleName() {
		return "ROLE_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
	}
}
