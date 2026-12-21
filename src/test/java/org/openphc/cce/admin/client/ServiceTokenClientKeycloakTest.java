package org.openphc.cce.admin.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.config.KeycloakProperties;
import org.openphc.cce.admin.support.KeycloakTestContainer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The service token from a real Keycloak loaded with local/keycloak/cce-realm-local.json: it must pass the
 * gateway's checks on the sync endpoint (audience, and the role it asks for).
 */
class ServiceTokenClientKeycloakTest {

	private final ObjectMapper objectMapper = new ObjectMapper();

	@Test
	void tokenIsMeantForTheGatewayAndCarriesTheSyncRole() throws IOException {
		ServiceTokenClient client = new ServiceTokenClient(properties(KeycloakTestContainer.CLIENT_SECRET),
				objectMapper);

		JsonNode claims = claims(client.fetchToken());

		// The local gateway's JWT_AUDIENCE and JWT_ROLES_CLAIM_PATH (local/gateway.env.example)
		assertThat(audience(claims)).contains("account");
		assertThat(texts(claims.path("realm_access").path("roles"))).contains("permission-sync");
	}

	@Test
	void wrongSecretIsRefusedByKeycloak() {
		ServiceTokenClient client = new ServiceTokenClient(properties("not-the-secret"), objectMapper);

		assertThatThrownBy(client::fetchToken).isInstanceOf(ServiceTokenException.class)
				.hasMessage("Keycloak refused this service's client id or secret (HTTP 401)");
	}

	// ---- helpers ----

	private KeycloakProperties properties(String secret) {
		return new KeycloakProperties(KeycloakTestContainer.baseUrl(), KeycloakTestContainer.REALM,
				KeycloakTestContainer.CLIENT_ID, secret);
	}

	/** The middle part of a token is its claims, as base64url-encoded JSON. */
	private JsonNode claims(String token) throws IOException {
		String[] parts = token.split("\\.");
		byte[] json = Base64.getUrlDecoder().decode(parts[1]);
		return objectMapper.readTree(new String(json, StandardCharsets.UTF_8));
	}

	/** Keycloak sends "aud" as plain text when there is one audience, as a list when there are more. */
	private List<String> audience(JsonNode claims) {
		JsonNode aud = claims.path("aud");
		if (aud.isTextual()) {
			List<String> one = new ArrayList<>();
			one.add(aud.asText());
			return one;
		}
		return texts(aud);
	}

	private List<String> texts(JsonNode array) {
		List<String> values = new ArrayList<>();
		for (JsonNode value : array) {
			values.add(value.asText());
		}
		return values;
	}
}
