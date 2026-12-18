package org.openphc.cce.admin.e2e.support;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * The local Keycloak (realm cce on :8180): logs users in the way a browser does, and looks inside through the
 * Admin REST API (realm roles, a user's roles, enabled or not). Local only.
 */
public final class Keycloak {

	private static final String URL = "http://localhost:8180";
	private static final String REALM = "cce";
	private static final String ADMIN_URL = URL + "/admin/realms/" + REALM;

	// The public test client from local/keycloak/cce-realm-local.json; nothing listens on the redirect address
	private static final String LOGIN_CLIENT = "cce-admin-local";
	private static final String REDIRECT_URI = "http://localhost:9999/callback";

	// <form … action="ADDRESS"> on Keycloak's login page
	private static final Pattern FORM_ACTION = Pattern.compile("action=\"([^\"]*)\"");
	// …/callback?…&code=CODE&…
	private static final Pattern CODE = Pattern.compile("[?&]code=([^&]*)");

	private static final ObjectMapper JSON = new ObjectMapper();

	private final HttpClient client = HttpClient.newHttpClient();

	/** The outcome of a login: a token, or the page Keycloak showed instead (e.g. "Account is disabled"). */
	public record Login(String token, String page) {

		public boolean succeeded() {
			return token != null;
		}
	}

	/** A token for superadmin, the local first admin (password from .env). */
	public String adminToken() {
		return tokenFor("superadmin", LocalEnv.get("SUPERADMIN_PASSWORD"));
	}

	/** A token for this user; stops the scenario when the login fails. */
	public String tokenFor(String username, String password) {
		Login login = login(username, password);
		if (!login.succeeded()) {
			throw new IllegalStateException("Login failed for " + username + ". Keycloak's page: " + login.page());
		}
		return login.token();
	}

	/**
	 * Logs in the way a browser does (authorization code flow), as local/get-token.sh does, so the token has
	 * auth_time like a real login:
	 *   1. open the login page   2. submit username and password   3. read the code from the redirect
	 *   4. swap the code for a token
	 */
	public Login login(String username, String password) {
		// Don't follow redirects: step 3 only reads where the redirect points
		HttpClient browser = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

		// 1. Open the login page and find its form
		String authUrl = URL + "/realms/" + REALM + "/protocol/openid-connect/auth?client_id=" + LOGIN_CLIENT
				+ "&response_type=code&scope=openid&redirect_uri=" + REDIRECT_URI;
		HttpResponse<String> loginPage = send(browser, HttpRequest.newBuilder(URI.create(authUrl)).GET().build());
		Matcher form = FORM_ACTION.matcher(loginPage.body());
		if (!form.find()) {
			throw new IllegalStateException("No login form from Keycloak at " + authUrl);
		}
		// In HTML "&amp;" means "&"
		String formUrl = form.group(1).replace("&amp;", "&");

		// Keycloak remembers the login between steps 1 and 2 with cookies; send them back, as a browser does
		String cookies = cookiesFrom(loginPage);

		// 2. Submit username and password with those cookies
		HttpRequest submit = HttpRequest.newBuilder(URI.create(formUrl))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.header("Cookie", cookies)
				.POST(HttpRequest.BodyPublishers.ofString(formBody(Map.of("username", username, "password", password))))
				.build();
		HttpResponse<String> afterSubmit = send(browser, submit);

		// 3. A redirect with a code means the login worked; anything else is Keycloak's page saying why not
		String location = afterSubmit.headers().firstValue("Location").orElse("");
		Matcher code = CODE.matcher(location);
		if (!code.find()) {
			return new Login(null, afterSubmit.body());
		}

		// 4. Swap the code for a token
		HttpResponse<String> tokenReply = send(client, formPost(URL + "/realms/" + REALM
				+ "/protocol/openid-connect/token", Map.of("grant_type", "authorization_code", "client_id",
						LOGIN_CLIENT, "code", code.group(1), "redirect_uri", REDIRECT_URI)));
		String token = readJson(tokenReply.body()).path("access_token").asText(null);
		if (token == null) {
			throw new IllegalStateException("No token from Keycloak: " + tokenReply.body());
		}
		return new Login(token, null);
	}

	/** Does realm cce have this realm role? */
	public boolean realmRoleExists(String roleName) {
		HttpResponse<String> reply = adminGet("/roles/" + encode(roleName));
		return reply.statusCode() == 200;
	}

	/** The Keycloak id of a realm role, found by name; stops the scenario if there is none. */
	public String realmRoleId(String roleName) {
		return realmRole(roleName).path("id").asText();
	}

	/** Is this realm role one of the admin service's roles, marked cceAdmin=true? */
	public boolean isMarkedAsOurs(String roleName) {
		JsonNode mark = realmRole(roleName).path("attributes").path("cceAdmin");
		return mark.size() == 1 && "true".equals(mark.get(0).asText());
	}

	/** The realm role's own description, which the gateway sync writes from the role's rules. */
	public String realmRoleDescription(String roleName) {
		return realmRole(roleName).path("description").asText(null);
	}

	/** The keys of the menus inside a realm role (its menu:<key> client role composites), A to Z. */
	public List<String> menuKeysOf(String roleName) {
		HttpResponse<String> reply = adminGet("/roles/" + encode(roleName) + "/composites");
		List<String> keys = new ArrayList<>();
		for (JsonNode composite : readJson(reply.body())) {
			String name = composite.path("name").asText();
			if (composite.path("clientRole").asBoolean() && name.startsWith("menu:")) {
				keys.add(name.substring("menu:".length()));
			}
		}
		keys.sort(null);
		return keys;
	}

	private JsonNode realmRole(String roleName) {
		HttpResponse<String> reply = adminGet("/roles/" + encode(roleName));
		if (reply.statusCode() != 200) {
			throw new IllegalStateException("No realm role " + roleName + " in Keycloak: " + reply.statusCode());
		}
		return readJson(reply.body());
	}

	/** The Keycloak id of a user, found by exact username. */
	public String userId(String username) {
		HttpResponse<String> reply = adminGet("/users?exact=true&username=" + encode(username));
		JsonNode users = readJson(reply.body());
		if (users.size() != 1) {
			throw new IllegalStateException("Expected 1 Keycloak user " + username + ", found " + users.size());
		}
		return users.get(0).path("id").asText();
	}

	/** The realm roles given straight to the user (role mappings), names only. */
	public List<String> realmRolesOf(String keycloakUserId) {
		HttpResponse<String> reply = adminGet("/users/" + keycloakUserId + "/role-mappings/realm");
		List<String> names = new ArrayList<>();
		for (JsonNode role : readJson(reply.body())) {
			names.add(role.path("name").asText());
		}
		return names;
	}

	/** Can the account log in at all (Keycloak's "enabled" switch)? */
	public boolean isEnabled(String keycloakUserId) {
		HttpResponse<String> reply = adminGet("/users/" + keycloakUserId);
		return readJson(reply.body()).path("enabled").asBoolean();
	}

	/**
	 * Users made by POST /users have no password and must choose one at their first login, which a test can't do.
	 * So set one straight in Keycloak and drop that pending step. Local only, never through the admin service.
	 */
	public void setPassword(String username, String password) {
		String id = userId(username);

		ObjectNode credential = JSON.createObjectNode();
		credential.put("type", "password");
		credential.put("value", password);
		credential.put("temporary", false);
		adminPut("/users/" + id + "/reset-password", credential);

		// Read the user, clear the pending "Update Password", write it back
		ObjectNode user = (ObjectNode) readJson(adminGet("/users/" + id).body());
		user.putArray("requiredActions");
		adminPut("/users/" + id, user);
	}

	// --- Admin REST API, logged in as the master-realm admin from .env ---

	private HttpResponse<String> adminGet(String path) {
		HttpRequest request = HttpRequest.newBuilder(URI.create(ADMIN_URL + path))
				.header("Authorization", "Bearer " + masterAdminToken())
				.GET()
				.build();
		return send(client, request);
	}

	private void adminPut(String path, JsonNode body) {
		HttpRequest request = HttpRequest.newBuilder(URI.create(ADMIN_URL + path))
				.header("Authorization", "Bearer " + masterAdminToken())
				.header("Content-Type", "application/json")
				.PUT(HttpRequest.BodyPublishers.ofString(body.toString()))
				.build();
		HttpResponse<String> reply = send(client, request);
		if (reply.statusCode() >= 300) {
			throw new IllegalStateException("PUT " + path + " → " + reply.statusCode() + " " + reply.body());
		}
	}

	/** A fresh admin token for each call: it lives only 60 seconds, and a scenario is short anyway. */
	private String masterAdminToken() {
		HttpResponse<String> reply = send(client, formPost(URL + "/realms/master/protocol/openid-connect/token",
				Map.of("grant_type", "password", "client_id", "admin-cli", "username",
						LocalEnv.get("KEYCLOAK_ADMIN_USER"), "password", LocalEnv.get("KEYCLOAK_ADMIN_PASSWORD"))));
		String token = readJson(reply.body()).path("access_token").asText(null);
		if (token == null) {
			throw new IllegalStateException("Keycloak admin login failed: " + reply.body());
		}
		return token;
	}

	// --- small helpers ---

	private static HttpRequest formPost(String url, Map<String, String> fields) {
		return HttpRequest.newBuilder(URI.create(url))
				.header("Content-Type", "application/x-www-form-urlencoded")
				.POST(HttpRequest.BodyPublishers.ofString(formBody(fields)))
				.build();
	}

	/** name=value&name=value, each part URL-encoded, as an HTML form sends it. */
	private static String formBody(Map<String, String> fields) {
		StringBuilder form = new StringBuilder();
		for (Map.Entry<String, String> field : fields.entrySet()) {
			if (form.length() > 0) {
				form.append('&');
			}
			form.append(encode(field.getKey())).append('=').append(encode(field.getValue()));
		}
		return form.toString();
	}

	/** The cookies a reply sets, ready for a Cookie header: "A=1; B=2" (each Set-Cookie up to its first ";"). */
	private static String cookiesFrom(HttpResponse<String> reply) {
		StringBuilder cookies = new StringBuilder();
		for (String setCookie : reply.headers().allValues("Set-Cookie")) {
			int end = setCookie.indexOf(';');
			String nameAndValue = setCookie;
			if (end >= 0) {
				nameAndValue = setCookie.substring(0, end);
			}
			if (cookies.length() > 0) {
				cookies.append("; ");
			}
			cookies.append(nameAndValue);
		}
		return cookies.toString();
	}

	private static HttpResponse<String> send(HttpClient httpClient, HttpRequest request) {
		try {
			return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
		} catch (IOException e) {
			throw new IllegalStateException("Keycloak not reachable at " + URL + ". Run: docker compose up -d", e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while calling Keycloak", e);
		}
	}

	private static JsonNode readJson(String body) {
		try {
			return JSON.readTree(body);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("Keycloak answered something that is not JSON: " + body, e);
		}
	}

	private static String encode(String value) {
		return URLEncoder.encode(value, StandardCharsets.UTF_8);
	}
}
