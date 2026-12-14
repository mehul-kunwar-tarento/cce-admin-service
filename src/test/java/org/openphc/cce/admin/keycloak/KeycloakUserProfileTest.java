package org.openphc.cce.admin.keycloak;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.support.KeycloakTestContainer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The user profile in the realm file: Keycloak keeps the attributes it declares, drops the ones it
 * doesn't, and a user can't change their own status. Runs against a real Keycloak.
 */
class KeycloakUserProfileTest {

	private static final String PASSWORD = "Test-password-1";

	private final HttpClient http = HttpClient.newHttpClient();
	private final ObjectMapper json = new ObjectMapper();
	private final String keycloak = KeycloakTestContainer.baseUrl();
	private final String usersUrl = keycloak + "/admin/realms/" + KeycloakTestContainer.REALM + "/users";

	@Test
	void declaredAttributesAreKept() throws Exception {
		ObjectNode user = newUser();
		ObjectNode attributes = user.putObject("attributes");
		attributes.putArray("cceAdmin").add("true");
		attributes.putArray("status").add("ACTIVE");

		String id = createUser(user);

		JsonNode saved = getUser(id).get("attributes");
		assertThat(saved.get("cceAdmin").get(0).asText()).isEqualTo("true");
		assertThat(saved.get("status").get(0).asText()).isEqualTo("ACTIVE");
	}

	@Test
	void undeclaredAttributeIsDropped() throws Exception {
		ObjectNode user = newUser();
		user.putObject("attributes").putArray("foo").add("bar");

		String id = createUser(user);

		JsonNode saved = getUser(id).get("attributes");
		boolean hasFoo = false;
		if (saved != null) {
			hasFoo = saved.has("foo");
		}
		assertThat(hasFoo).isFalse();
	}

	@Test
	void userCannotChangeOwnStatus() throws Exception {
		ObjectNode user = newUser();
		user.putObject("attributes").putArray("status").add("LOCKED");
		ArrayNode credentials = user.putArray("credentials");
		ObjectNode password = credentials.addObject();
		password.put("type", "password");
		password.put("value", PASSWORD);
		password.put("temporary", false);
		String id = createUser(user);

		// The user tries to set themselves ACTIVE through Keycloak's account API
		String userToken = passwordToken(user.get("username").asText());
		ObjectNode ownUpdate = json.createObjectNode();
		ownUpdate.put("username", user.get("username").asText());
		ownUpdate.put("email", user.get("email").asText());
		ownUpdate.put("firstName", user.get("firstName").asText());
		ownUpdate.put("lastName", user.get("lastName").asText());
		ownUpdate.putObject("attributes").putArray("status").add("ACTIVE");
		HttpRequest request = HttpRequest.newBuilder(URI.create(keycloak + "/realms/cce/account/"))
				.header("Authorization", "Bearer " + userToken)
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(ownUpdate.toString()))
				.build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());

		// The token was accepted, so it was the profile rules that kept the status, not a failed login
		assertThat(response.statusCode()).as(response.body()).isNotIn(401, 403);
		// The status is unchanged
		JsonNode saved = getUser(id).get("attributes");
		assertThat(saved.get("status").get(0).asText()).isEqualTo("LOCKED");
	}

	// A user that can log in: Keycloak 26 needs email and names for that
	private ObjectNode newUser() {
		String username = "profile-" + UUID.randomUUID().toString().substring(0, 8);
		ObjectNode user = json.createObjectNode();
		user.put("username", username);
		user.put("email", username + "@test.local");
		user.put("emailVerified", true);
		user.put("firstName", "Test");
		user.put("lastName", "User");
		user.put("enabled", true);
		return user;
	}

	// Creates the user as our service account and returns its Keycloak id
	private String createUser(ObjectNode user) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create(usersUrl))
				.header("Authorization", "Bearer " + serviceAccountToken())
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(user.toString()))
				.build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
		String location = response.headers().firstValue("Location").orElseThrow();
		return location.substring(location.lastIndexOf('/') + 1);
	}

	private JsonNode getUser(String id) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create(usersUrl + "/" + id))
				.header("Authorization", "Bearer " + serviceAccountToken())
				.GET()
				.build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return json.readTree(response.body());
	}

	private String serviceAccountToken() throws Exception {
		String form = "grant_type=client_credentials"
				+ "&client_id=" + KeycloakTestContainer.CLIENT_ID
				+ "&client_secret=" + KeycloakTestContainer.CLIENT_SECRET;
		return token(form);
	}

	// Our own clients have password login off; Keycloak's built-in admin-cli client allows it
	private String passwordToken(String username) throws Exception {
		String form = "grant_type=password"
				+ "&client_id=admin-cli"
				+ "&username=" + URLEncoder.encode(username, StandardCharsets.UTF_8)
				+ "&password=" + URLEncoder.encode(PASSWORD, StandardCharsets.UTF_8);
		return token(form);
	}

	private String token(String form) throws Exception {
		String tokenUrl = keycloak + "/realms/" + KeycloakTestContainer.REALM + "/protocol/openid-connect/token";
		HttpRequest request = HttpRequest.newBuilder(URI.create(tokenUrl))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(form))
				.build();
		HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
		return json.readTree(response.body()).get("access_token").asText();
	}
}
