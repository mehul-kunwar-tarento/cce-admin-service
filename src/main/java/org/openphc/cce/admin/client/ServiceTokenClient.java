package org.openphc.cce.admin.client;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import org.openphc.cce.admin.config.KeycloakProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StreamUtils;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Gets this service's own access token from Keycloak (client credentials), a fresh one on every call.
 * No cache: the roles inside a token are fixed when it is issued, so a cached token would keep hiding a
 * role that was just given in Keycloak until it expires. The calls that need it are rare.
 */
@Component
public class ServiceTokenClient {

	// Longest wait for Keycloak to connect, and again to answer
	static final Duration TIMEOUT = Duration.ofSeconds(10);

	private final String baseUrl;
	private final String tokenUrl;
	private final String clientId;
	private final String clientSecret;
	private final Duration timeout;
	private final ObjectMapper objectMapper;
	private final RestClient restClient;

	// Two constructors, so Spring is told which one to use
	@Autowired
	public ServiceTokenClient(KeycloakProperties properties, ObjectMapper objectMapper) {
		this(properties, objectMapper, TIMEOUT);
	}

	/** Tests pass a shorter timeout. */
	ServiceTokenClient(KeycloakProperties properties, ObjectMapper objectMapper, Duration timeout) {
		this.baseUrl = properties.baseUrl();
		this.tokenUrl = baseUrl + "/realms/" + properties.realm() + "/protocol/openid-connect/token";
		this.clientId = properties.clientId();
		this.clientSecret = properties.clientSecret();
		this.timeout = timeout;
		this.objectMapper = objectMapper;

		HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(timeout);
		this.restClient = RestClient.builder().requestFactory(requestFactory).build();
	}

	/** The token as text; throws ServiceTokenException with the reason when Keycloak gives none. */
	public String fetchToken() {
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("grant_type", "client_credentials");
		form.add("client_id", clientId);
		form.add("client_secret", clientSecret);

		Reply reply;
		try {
			// exchange hands over any status without throwing, so this class decides what it means
			reply = restClient.post().uri(tokenUrl).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
					.exchange((request, response) -> readReply(response));
		} catch (ResourceAccessException e) {
			throw new ServiceTokenException(noAnswerReason(e));
		}

		if (reply.status() == 401) {
			throw new ServiceTokenException("Keycloak refused this service's client id or secret (HTTP 401)");
		}
		if (reply.status() != 200) {
			throw new ServiceTokenException("HTTP " + reply.status());
		}
		String token = accessToken(reply.body());
		if (token == null) {
			throw new ServiceTokenException("HTTP 200 without an access token");
		}
		return token;
	}

	private record Reply(int status, String body) {
	}

	private Reply readReply(ClientHttpResponse response) throws IOException {
		int status = response.getStatusCode().value();
		String body = StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8);
		return new Reply(status, body);
	}

	/** Null when the body is not JSON or has no usable "access_token". */
	private String accessToken(String body) {
		if (body == null || body.isBlank()) {
			return null;
		}
		JsonNode json;
		try {
			json = objectMapper.readTree(body);
		} catch (IOException notJson) {
			return null;
		}
		JsonNode token = json.get("access_token");
		if (token == null || !token.isTextual() || token.asText().isBlank()) {
			return null;
		}
		return token.asText();
	}

	private String noAnswerReason(ResourceAccessException e) {
		if (HttpFailures.isTimeout(e)) {
			return "Keycloak did not answer within " + timeout.toSeconds() + "s";
		}
		return "Keycloak not reachable at " + baseUrl;
	}
}
