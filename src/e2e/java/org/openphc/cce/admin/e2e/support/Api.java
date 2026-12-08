package org.openphc.cce.admin.e2e.support;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * HTTP calls to the local stack, the way a console makes them: through the real gateway (:8095), or straight to
 * this service (:8085) where a scenario says so. A 4xx or 5xx is returned, not thrown: the scenario decides what
 * is right.
 */
public final class Api {

	public static final String GATEWAY_URL = "http://localhost:8095";
	public static final String SERVICE_URL = "http://localhost:8085";

	private static final ObjectMapper JSON = new ObjectMapper();

	private final String baseUrl;
	private final HttpClient client = HttpClient.newHttpClient();

	private Api(String baseUrl) {
		this.baseUrl = baseUrl;
	}

	/** Calls through the real gateway: token check, role rules, then forwarded to the service. */
	public static Api gateway() {
		return new Api(GATEWAY_URL);
	}

	/** Calls straight to the service, past the gateway. */
	public static Api service() {
		return new Api(SERVICE_URL);
	}

	/**
	 * Stops the scenario before its first step when :8095 is not the real gateway. The real one answers
	 * /actuator/health with 200; the stand-in (local/FakeGateway.java) answers 404 and syncs nothing.
	 */
	public static void requireRealGateway() {
		Reply health = gateway().get("/actuator/health", null);
		if (health.status() == 200) {
			return;
		}
		if (health.status() == 0) {
			throw new IllegalStateException("Nothing answers on " + GATEWAY_URL + ". Start it: ./local/start-gateway.sh");
		}
		throw new IllegalStateException(GATEWAY_URL + " is not the real gateway (/actuator/health → " + health.status()
				+ "). Is the stand-in running? Stop it by its port, then: ./local/start-gateway.sh");
	}

	public Reply get(String path, String token) {
		return send("GET", path, token, null);
	}

	public Reply post(String path, String token, Object body) {
		return send("POST", path, token, body);
	}

	public Reply put(String path, String token, Object body) {
		return send("PUT", path, token, body);
	}

	public Reply patch(String path, String token, Object body) {
		return send("PATCH", path, token, body);
	}

	/** Status 0 means nothing answered (connection refused). */
	private Reply send(String method, String path, String token, Object body) {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path));
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		if (body == null) {
			request.method(method, HttpRequest.BodyPublishers.noBody());
		} else {
			request.header("Content-Type", "application/json");
			request.method(method, HttpRequest.BodyPublishers.ofString(toJson(body)));
		}

		try {
			HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
			return new Reply(response.statusCode(), response.body());
		} catch (ConnectException refused) {
			return new Reply(0, "");
		} catch (IOException e) {
			throw new IllegalStateException(method + " " + baseUrl + path + " failed: " + e, e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(method + " " + baseUrl + path + " was interrupted", e);
		}
	}

	private static String toJson(Object body) {
		try {
			return JSON.writeValueAsString(body);
		} catch (JsonProcessingException e) {
			throw new IllegalArgumentException("Body can't be written as JSON: " + body, e);
		}
	}
}
