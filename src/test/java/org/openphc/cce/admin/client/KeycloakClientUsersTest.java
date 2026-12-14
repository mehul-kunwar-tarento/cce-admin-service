package org.openphc.cce.admin.client;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.keycloak.OAuth2Constants;
import org.keycloak.admin.client.CreatedResponseUtil;
import org.keycloak.admin.client.Keycloak;
import org.keycloak.admin.client.KeycloakBuilder;
import org.keycloak.representations.idm.CredentialRepresentation;
import org.keycloak.representations.idm.UserRepresentation;
import org.openphc.cce.admin.config.KeycloakProperties;
import org.openphc.cce.admin.support.KeycloakTestContainer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.ws.rs.core.Response;

/** The user calls added for Keycloak as the store, against a real Keycloak. */
class KeycloakClientUsersTest {

	private static final String PASSWORD = "Test-password-1";

	private final KeycloakProperties properties = new KeycloakProperties(KeycloakTestContainer.baseUrl(),
			KeycloakTestContainer.REALM, KeycloakTestContainer.CLIENT_ID, KeycloakTestContainer.CLIENT_SECRET);
	private final KeycloakAdminClient client = new KeycloakAdminClient(properties);
	// Keycloak's own library logged in as our service account, used to set up users and to look behind the client
	private final Keycloak adminLibrary = KeycloakBuilder.builder()
			.serverUrl(properties.baseUrl())
			.realm(properties.realm())
			.grantType(OAuth2Constants.CLIENT_CREDENTIALS)
			.clientId(properties.clientId())
			.clientSecret(properties.clientSecret())
			.build();
	private final HttpClient http = HttpClient.newHttpClient();
	private final ObjectMapper json = new ObjectMapper();

	// JUnit makes a new test object for every test, so each one closes its own connection
	@AfterEach
	void closeAdminLibrary() {
		adminLibrary.close();
	}

	@Test
	void userIsFoundByIdWithEverything() {
		String username = newUsername();
		String id = createUser(username, Map.of("cceAdmin", "true", "status", "ACTIVE"));

		Optional<KeycloakUser> found = client.findUserById(id);

		assertThat(found).isPresent();
		KeycloakUser user = found.get();
		assertThat(user.id()).isEqualTo(id);
		assertThat(user.username()).isEqualTo(username);
		assertThat(user.email()).isEqualTo(username + "@test.local");
		assertThat(user.firstName()).isEqualTo("Test");
		assertThat(user.lastName()).isEqualTo("User");
		assertThat(user.enabled()).isTrue();
		assertThat(user.createdTimestamp()).isPositive();
		assertThat(user.attributes()).containsEntry("cceAdmin", "true").containsEntry("status", "ACTIVE");
	}

	@Test
	void unknownUserIsEmpty() {
		assertThat(client.findUserById(UUID.randomUUID().toString())).isEmpty();
	}

	@Test
	void usersWithAttributeAreReadAcrossPages() {
		// A value no other test uses, so only these users match
		String scope = "scope-" + UUID.randomUUID();
		List<String> ids = new ArrayList<>();
		// One more than a page, so a second page must be read
		for (int i = 0; i <= KeycloakAdminClient.PAGE_SIZE; i++) {
			ids.add(createUser(newUsername(), Map.of("facilityScope", scope)));
		}
		createUser(newUsername(), Map.of("facilityScope", "other-" + scope));

		List<KeycloakUser> found = client.listUsersWithAttribute("facilityScope", scope);

		assertThat(found).extracting(KeycloakUser::id).containsExactlyInAnyOrderElementsOf(ids);
		assertThat(found.get(0).attributes()).containsEntry("facilityScope", scope);
	}

	@Test
	void usersWithAttributeIncludeDisabledUsers() {
		String scope = "scope-" + UUID.randomUUID();
		String id = createUser(newUsername(), Map.of("facilityScope", scope));
		client.setEnabled(id, false);

		List<KeycloakUser> found = client.listUsersWithAttribute("facilityScope", scope);

		assertThat(found).extracting(KeycloakUser::id).containsExactly(id);
		assertThat(found.get(0).enabled()).isFalse();
	}

	@Test
	void userIdsOfARealmRole() {
		KeycloakRole role = client.createRealmRole("ROLE_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(),
				Map.of("cceAdmin", "true"));
		String first = createUser(newUsername(), Map.of());
		String second = createUser(newUsername(), Map.of());
		createUser(newUsername(), Map.of());
		client.assignRealmRoles(first, List.of(role.name()));
		client.assignRealmRoles(second, List.of(role.name()));

		assertThat(client.listUserIdsWithRealmRole(role.name())).containsExactlyInAnyOrder(first, second);
	}

	@Test
	void realmRoleNamesOfAUser() {
		String id = createUser(newUsername(), Map.of());
		client.assignRealmRoles(id, List.of("SUPER_ADMIN"));

		assertThat(client.listRealmRoleNames(id)).contains("SUPER_ADMIN", "default-roles-cce");
	}

	@Test
	void setAttributesKeepsTheOthers() {
		String id = createUser(newUsername(), Map.of("cceAdmin", "true", "status", "ACTIVE"));
		KeycloakUser before = client.findUserById(id).orElseThrow();

		client.setUserAttributes(id, Map.of("lastLoginAt", "2026-12-14T09:00:00Z"));

		KeycloakUser after = client.findUserById(id).orElseThrow();
		assertThat(after.attributes()).containsEntry("cceAdmin", "true").containsEntry("status", "ACTIVE")
				.containsEntry("lastLoginAt", "2026-12-14T09:00:00Z");
		assertThat(after.email()).isEqualTo(before.email());
		assertThat(after.firstName()).isEqualTo(before.firstName());
		assertThat(after.lastName()).isEqualTo(before.lastName());
		assertThat(after.enabled()).isTrue();
	}

	@Test
	void setAttributesReplacesAValue() {
		String id = createUser(newUsername(), Map.of("cceAdmin", "true", "status", "ACTIVE"));

		client.setUserAttributes(id, Map.of("status", "LOCKED"));

		assertThat(client.findUserById(id).orElseThrow().attributes()).containsEntry("status", "LOCKED")
				.containsEntry("cceAdmin", "true");
	}

	@Test
	void logoutEndsTheRefreshToken() throws Exception {
		String username = newUsername();
		String id = createUser(username, Map.of());
		setPassword(id);
		String refreshToken = login(username).get("refresh_token").asText();
		assertThat(refresh(refreshToken).statusCode()).isEqualTo(200);

		client.logoutUser(id);

		HttpResponse<String> afterLogout = refresh(refreshToken);
		assertThat(afterLogout.statusCode()).isEqualTo(400);
		assertThat(afterLogout.body()).contains("invalid_grant");
	}

	// A user that can log in: Keycloak 26 needs email and names for that
	private String createUser(String username, Map<String, String> attributes) {
		UserRepresentation user = new UserRepresentation();
		user.setUsername(username);
		user.setEmail(username + "@test.local");
		user.setEmailVerified(true);
		user.setFirstName("Test");
		user.setLastName("User");
		user.setEnabled(true);
		Map<String, List<String>> values = new LinkedHashMap<>();
		for (Map.Entry<String, String> attribute : attributes.entrySet()) {
			values.put(attribute.getKey(), List.of(attribute.getValue()));
		}
		user.setAttributes(values);
		try (Response response = adminLibrary.realm(KeycloakTestContainer.REALM).users().create(user)) {
			assertThat(response.getStatus()).isEqualTo(201);
			return CreatedResponseUtil.getCreatedId(response);
		}
	}

	private void setPassword(String id) {
		CredentialRepresentation password = new CredentialRepresentation();
		password.setType(CredentialRepresentation.PASSWORD);
		password.setValue(PASSWORD);
		password.setTemporary(false);
		adminLibrary.realm(KeycloakTestContainer.REALM).users().get(id).resetPassword(password);
	}

	// Our own clients have password login off; Keycloak's built-in admin-cli client allows it
	private JsonNode login(String username) throws Exception {
		String form = "grant_type=password&client_id=admin-cli"
				+ "&username=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
				+ "&password=" + URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8);
		HttpResponse<String> response = postToken(form);
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return json.readTree(response.body());
	}

	private HttpResponse<String> refresh(String refreshToken) throws Exception {
		String form = "grant_type=refresh_token&client_id=admin-cli"
				+ "&refresh_token=" + URLEncoder.encode(refreshToken, StandardCharsets.UTF_8);
		return postToken(form);
	}

	private HttpResponse<String> postToken(String form) throws Exception {
		String tokenUrl = properties.baseUrl() + "/realms/" + KeycloakTestContainer.REALM
				+ "/protocol/openid-connect/token";
		HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(form))
				.build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private String newUsername() {
		return "user-" + UUID.randomUUID().toString().substring(0, 8);
	}
}
