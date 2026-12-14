package org.openphc.cce.admin.support;

import java.time.Duration;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

/**
 * A real Keycloak for tests, loaded with the same realm file as the local stack
 * (local/keycloak/cce-realm-local.json), so tests check the file that is actually used.
 *
 * Keycloak takes about 15 seconds to start, so one container is shared by every test class in the
 * run. It starts on the first call to baseUrl() and is removed by Testcontainers when the run ends.
 */
public final class KeycloakTestContainer {

	public static final String REALM = "cce";
	public static final String CLIENT_ID = "cce-admin-service";
	public static final String CLIENT_SECRET = "test-secret";

	// Same version as docker-compose.yml
	private static final String IMAGE = "quay.io/keycloak/keycloak:26.5.4";
	// Gradle runs tests from the project folder, so this path is the real realm file
	private static final String REALM_FILE = "local/keycloak/cce-realm-local.json";
	private static final String IMPORT_FOLDER = "/opt/keycloak/data/import/";
	private static final int HTTP_PORT = 8080;

	private static GenericContainer<?> container;

	private KeycloakTestContainer() {
	}

	/** Base URL of the running Keycloak, e.g. http://localhost:32781. Starts it on the first call. */
	public static synchronized String baseUrl() {
		if (container == null) {
			container = start();
		}
		return "http://" + container.getHost() + ":" + container.getMappedPort(HTTP_PORT);
	}

	private static GenericContainer<?> start() {
		GenericContainer<?> keycloak = new GenericContainer<>(DockerImageName.parse(IMAGE));
		keycloak.withExposedPorts(HTTP_PORT);
		// The realm file reads the client secret from this variable
		keycloak.withEnv("KEYCLOAK_CLIENT_SECRET", CLIENT_SECRET);
		keycloak.withCopyFileToContainer(MountableFile.forHostPath(REALM_FILE), IMPORT_FOLDER + "cce-realm-local.json");
		keycloak.withCommand("start-dev", "--import-realm");
		// The realm answers only after the import has finished
		keycloak.waitingFor(Wait.forHttp("/realms/" + REALM).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)));
		keycloak.start();
		return keycloak;
	}
}
