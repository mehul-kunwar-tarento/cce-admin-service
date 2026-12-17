package org.openphc.cce.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakException;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.security.TestTokens;
import org.openphc.cce.admin.support.KeycloakMenus;
import org.openphc.cce.admin.support.KeycloakTestContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Two creates with the same key at the same moment: one wins, the other gets 409, never 500.
 * A real server, a real Keycloak and real commits (two requests can't share one test transaction), so each test
 * starts clean.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class MenuKeyRaceTest {

	private static final int REQUESTS = 10;

	@Container
	@ServiceConnection
	static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

	static TestTokens tokens = new TestTokens();

	@DynamicPropertySource
	static void settings(DynamicPropertyRegistry registry) {
		registry.add("JWT_ISSUER", () -> TestTokens.ISSUER);
		registry.add("JWT_AUDIENCE", () -> TestTokens.AUDIENCE);
		registry.add("KEYCLOAK_BASE_URL", KeycloakTestContainer::baseUrl);
		registry.add("KEYCLOAK_CLIENT_SECRET", () -> KeycloakTestContainer.CLIENT_SECRET);
		registry.add("GATEWAY_BASE_URL", () -> "http://127.0.0.1:2");
		registry.add("JWT_JWK_SET_URI", tokens::jwkSetUri);
	}

	@AfterAll
	static void stopJwksServer() {
		tokens.stop();
	}

	@LocalServerPort
	private int port;

	// The real client, so a test can make the existence check miss
	@MockitoSpyBean
	private KeycloakClient keycloakClient;

	@Autowired
	private JdbcTemplate jdbc;

	private final HttpClient http = HttpClient.newHttpClient();

	@BeforeEach
	void startClean() {
		jdbc.update("DELETE FROM audit_log");
		jdbc.update("DELETE FROM users");
		jdbc.update("INSERT INTO users (keycloak_id, username, email, status) VALUES (?, ?, ?, ?)",
				"kc-admin", "admin", "admin@x.com", "ACTIVE");
		KeycloakMenus.resetToDefaults(keycloakClient);
	}

	@Test
	void constraintAloneGives409() throws Exception {
		// The check before the create misses, as it does for the slower of two racing requests: the menu list it
		// reads lacks dashboard, so only Keycloak's own refusal can stop the create
		doReturn(listWithout("menu:dashboard")).when(keycloakClient).listClientRoles();

		HttpResponse<String> response = postMenu("dashboard");
		// Back to the real client for the checks below
		reset(keycloakClient);

		assertThat(response.statusCode()).isEqualTo(409);
		assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"DUPLICATE_MENU_KEY\","
				+ "\"message\":\"A menu with key 'dashboard' already exists.\"}}");
		assertThat(KeycloakMenus.count(keycloakClient)).isEqualTo(12);
		assertThat(count("SELECT count(*) FROM audit_log")).isZero();
	}

	@Test
	void keycloakErrorWithTheMenuThereAfterwardsIs409() throws Exception {
		// The losing request of a race: its check missed, then Keycloak's own database refused the create and
		// Keycloak answered 500 instead of 409
		doReturn(listWithout("menu:dashboard")).doCallRealMethod().when(keycloakClient).listClientRoles();
		doThrow(new KeycloakException("Keycloak at x: could not create client role menu:dashboard: ", "unknown_error",
				null)).when(keycloakClient).createClientRole(eq("menu:dashboard"), any());

		HttpResponse<String> response = postMenu("dashboard");
		reset(keycloakClient);

		assertThat(response.statusCode()).isEqualTo(409);
		assertThat(response.body()).contains("DUPLICATE_MENU_KEY");
		assertThat(count("SELECT count(*) FROM audit_log")).isZero();
	}

	@Test
	void keycloakErrorWithoutTheMenuIs502() throws Exception {
		doThrow(new KeycloakException("Keycloak at x: could not create client role menu:reports: ", "unknown_error",
				null)).when(keycloakClient).createClientRole(eq("menu:reports"), any());

		HttpResponse<String> response = postMenu("reports");
		reset(keycloakClient);

		assertThat(response.statusCode()).isEqualTo(502);
		assertThat(response.body()).isEqualTo("{\"error\":{\"code\":\"KEYCLOAK_SYNC_FAILED\","
				+ "\"message\":\"Keycloak error: unknown_error.\"}}");
		assertThat(KeycloakMenus.count(keycloakClient)).isEqualTo(12);
		assertThat(count("SELECT count(*) FROM audit_log")).isZero();
	}

	@Test
	void tenParallelCreatesGiveOne201() throws Exception {
		CountDownLatch startGate = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(REQUESTS);
		List<Future<Integer>> results = new ArrayList<>();
		for (int i = 0; i < REQUESTS; i++) {
			results.add(pool.submit(() -> {
				startGate.await();
				return postMenu("reports").statusCode();
			}));
		}

		// Every thread is waiting at the gate; open it so all requests start together
		startGate.countDown();
		List<Integer> statuses = new ArrayList<>();
		for (Future<Integer> result : results) {
			statuses.add(result.get());
		}
		pool.shutdown();

		Collections.sort(statuses);
		List<Integer> expected = new ArrayList<>();
		expected.add(201);
		for (int i = 1; i < REQUESTS; i++) {
			expected.add(409);
		}
		assertThat(statuses).isEqualTo(expected);
		assertThat(KeycloakMenus.find(keycloakClient, "reports").name()).isEqualTo("menu:reports");
		assertThat(KeycloakMenus.count(keycloakClient)).isEqualTo(13);
		assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'MENU_CREATED'")).isEqualTo(1);
	}

	private HttpResponse<String> postMenu(String key) throws Exception {
		String body = "{\"key\":\"" + key + "\",\"label\":\"Reports\",\"path\":\"/" + key + "\","
				+ "\"type\":\"NAV\",\"sortOrder\":110}";
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/admin/v1/menus"))
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.header("Content-Type", "application/json")
				.POST(HttpRequest.BodyPublishers.ofString(body))
				.build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	/** Keycloak's client roles as they are now, without the named one. */
	private List<KeycloakRole> listWithout(String roleName) {
		List<KeycloakRole> roles = new ArrayList<>();
		for (KeycloakRole role : keycloakClient.listClientRoles()) {
			if (!role.name().equals(roleName)) {
				roles.add(role);
			}
		}
		return roles;
	}

	private int count(String sql) {
		return jdbc.queryForObject(sql, Integer.class);
	}
}
