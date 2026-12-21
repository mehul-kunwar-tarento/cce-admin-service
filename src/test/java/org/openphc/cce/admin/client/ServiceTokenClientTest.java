package org.openphc.cce.admin.client;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.ServerSocket;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.openphc.cce.admin.config.KeycloakProperties;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

/** Every answer of Keycloak's token URL, played by WireMock, and what the client makes of it. */
class ServiceTokenClientTest {

	private static final String TOKEN_PATH = "/realms/cce/protocol/openid-connect/token";

	// A fresh fake Keycloak on a free port; its stubs and recorded requests are cleared before each test
	@RegisterExtension
	static WireMockExtension keycloak = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort())
			.build();

	// ---- success ----

	@Test
	void returnsTheAccessToken() {
		keycloakAnswers(200, "{\"access_token\":\"abc.def.ghi\",\"expires_in\":300,\"token_type\":\"Bearer\"}");

		assertThat(client().fetchToken()).isEqualTo("abc.def.ghi");
	}

	@Test
	void requestIsAFormPostWithTheClientCredentials() {
		keycloakAnswers(200, "{\"access_token\":\"abc.def.ghi\"}");

		client().fetchToken();

		keycloak.verify(1, postRequestedFor(urlEqualTo(TOKEN_PATH))
				.withHeader("Content-Type", containing("application/x-www-form-urlencoded"))
				.withRequestBody(containing("grant_type=client_credentials"))
				.withRequestBody(containing("client_id=cce-admin-service"))
				.withRequestBody(containing("client_secret=test-secret")));
	}

	@Test
	void everyCallFetchesAFreshToken() {
		keycloakAnswers(200, "{\"access_token\":\"abc.def.ghi\"}");

		ServiceTokenClient client = client();
		client.fetchToken();
		client.fetchToken();

		keycloak.verify(2, postRequestedFor(urlEqualTo(TOKEN_PATH)));
	}

	// ---- Keycloak answered, but gave no token ----

	@Test
	void wrongSecretIsNamed() {
		keycloakAnswers(401, "{\"error\":\"unauthorized_client\",\"error_description\":\"Invalid client or Invalid client credentials\"}");

		assertThatThrownBy(() -> client().fetchToken()).isInstanceOf(ServiceTokenException.class)
				.hasMessage("Keycloak refused this service's client id or secret (HTTP 401)");
	}

	@Test
	void otherStatusGivesTheStatus() {
		keycloakAnswers(500, "{\"error\":\"unknown_error\"}");

		assertThatThrownBy(() -> client().fetchToken()).isInstanceOf(ServiceTokenException.class)
				.hasMessage("HTTP 500");
	}

	@Test
	void answerWithoutATokenIsAFailure() {
		keycloakAnswers(200, "{\"expires_in\":300}");
		assertThatThrownBy(() -> client().fetchToken()).isInstanceOf(ServiceTokenException.class)
				.hasMessage("HTTP 200 without an access token");

		keycloakAnswers(200, "<html>not Keycloak</html>");
		assertThatThrownBy(() -> client().fetchToken()).isInstanceOf(ServiceTokenException.class)
				.hasMessage("HTTP 200 without an access token");
	}

	// ---- Keycloak never answered ----

	@Test
	void unreachableKeycloakNamesTheUrl() throws IOException {
		String url = "http://localhost:" + closedPort();
		ServiceTokenClient client = new ServiceTokenClient(properties(url), new ObjectMapper(), Duration.ofSeconds(1));

		assertThatThrownBy(client::fetchToken).isInstanceOf(ServiceTokenException.class)
				.hasMessage("Keycloak not reachable at " + url);
	}

	@Test
	void silentKeycloakGivesUpAfterTheTimeout() {
		keycloak.stubFor(post(TOKEN_PATH).willReturn(aResponse().withStatus(200)
				.withBody("{\"access_token\":\"abc.def.ghi\"}").withFixedDelay(3000)));

		long start = System.nanoTime();
		assertThatThrownBy(() -> client().fetchToken()).isInstanceOf(ServiceTokenException.class)
				.hasMessage("Keycloak did not answer within 1s");
		Duration waited = Duration.ofNanos(System.nanoTime() - start);

		assertThat(waited).isLessThan(Duration.ofSeconds(2));
	}

	@Test
	void timeoutIsTenSeconds() {
		assertThat(ServiceTokenClient.TIMEOUT).isEqualTo(Duration.ofSeconds(10));
	}

	// ---- helpers ----

	/** Client pointed at the fake Keycloak, with a 1s timeout so the timeout test is quick. */
	private ServiceTokenClient client() {
		return new ServiceTokenClient(properties(keycloak.getRuntimeInfo().getHttpBaseUrl()), new ObjectMapper(),
				Duration.ofSeconds(1));
	}

	private KeycloakProperties properties(String baseUrl) {
		return new KeycloakProperties(baseUrl, "cce", "cce-admin-service", "test-secret");
	}

	private void keycloakAnswers(int status, String body) {
		keycloak.stubFor(post(TOKEN_PATH)
				.willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json").withBody(body)));
	}

	/** A port nothing listens on: open one, note its number, close it again. */
	private int closedPort() throws IOException {
		try (ServerSocket socket = new ServerSocket(0)) {
			return socket.getLocalPort();
		}
	}
}
