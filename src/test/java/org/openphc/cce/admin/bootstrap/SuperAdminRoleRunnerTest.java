package org.openphc.cce.admin.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.client.KeycloakAdminClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.config.KeycloakProperties;
import org.openphc.cce.admin.support.KeycloakTestContainer;

/** Marking SUPER_ADMIN in a real Keycloak. */
class SuperAdminRoleRunnerTest {

	private final KeycloakAdminClient client = new KeycloakAdminClient(new KeycloakProperties(
			KeycloakTestContainer.baseUrl(), KeycloakTestContainer.REALM, KeycloakTestContainer.CLIENT_ID,
			KeycloakTestContainer.CLIENT_SECRET));
	private final SuperAdminRoleRunner runner = new SuperAdminRoleRunner(client);

	@Test
	void superAdminIsMarkedAsTheSystemRole() {
		runner.run(null);

		Map<String, String> attributes = superAdmin().attributes();
		assertThat(attributes).containsEntry("cceAdmin", "true").containsEntry("isSystem", "true")
				.containsEntry("displayName", "Super Admin").containsKeys("createdAt", "updatedAt");
	}

	@Test
	void aMarkedRoleIsNeverChanged() {
		runner.run(null);
		KeycloakRole first = superAdmin();

		runner.run(null);

		assertThat(superAdmin()).isEqualTo(first);
	}

	@Test
	void keycloakDownDoesNotStopTheService() {
		// Nothing listens on port 1, so every call is refused at once
		KeycloakAdminClient unreachable = new KeycloakAdminClient(new KeycloakProperties("http://127.0.0.1:1",
				KeycloakTestContainer.REALM, KeycloakTestContainer.CLIENT_ID, KeycloakTestContainer.CLIENT_SECRET));

		assertThatCode(() -> new SuperAdminRoleRunner(unreachable).run(null)).doesNotThrowAnyException();
	}

	private KeycloakRole superAdmin() {
		return client.findRealmRoleByName(SuperAdminRoleRunner.SUPER_ADMIN).orElseThrow();
	}
}
