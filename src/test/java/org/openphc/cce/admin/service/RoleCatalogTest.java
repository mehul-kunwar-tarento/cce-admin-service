package org.openphc.cce.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.bootstrap.SuperAdminRoleRunner;
import org.openphc.cce.admin.client.KeycloakAdminClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.config.KeycloakProperties;
import org.openphc.cce.admin.dto.RoleResponse;
import org.openphc.cce.admin.support.KeycloakTestContainer;

/** Reading this service's roles from a real Keycloak. */
class RoleCatalogTest {

	private final KeycloakAdminClient client = new KeycloakAdminClient(new KeycloakProperties(
			KeycloakTestContainer.baseUrl(), KeycloakTestContainer.REALM, KeycloakTestContainer.CLIENT_ID,
			KeycloakTestContainer.CLIENT_SECRET));
	private final RoleCatalog catalog = new RoleCatalog(client);

	@Test
	void markedRoleIsReadWithEveryField() {
		Instant created = Instant.parse("2026-12-17T09:00:00.123456Z");
		Instant updated = Instant.parse("2026-12-17T10:00:00Z");
		KeycloakRole role = client.createRealmRole(newName(),
				RoleCatalog.attributes("Nurse", "Ward nurses", false, created, updated));

		Optional<RoleResponse> found = catalog.findById(UUID.fromString(role.id()));

		assertThat(found).contains(new RoleResponse(UUID.fromString(role.id()), role.name(), "Nurse", "Ward nurses",
				false, created, updated));
		assertThat(catalog.findByName(role.name())).isEqualTo(found);
	}

	@Test
	void noDescriptionIsNull() {
		Instant now = Instant.now();
		KeycloakRole role = client.createRealmRole(newName(), RoleCatalog.attributes("Nurse", null, false, now, now));

		assertThat(catalog.findById(UUID.fromString(role.id())).orElseThrow().description()).isNull();
	}

	@Test
	void unmarkedRolesAreNotOurs() {
		KeycloakRole unmarked = client.createRealmRole(newName(), Map.of());
		String defaultRolesId = client.findRealmRoleByName("default-roles-cce").orElseThrow().id();

		assertThat(catalog.findById(UUID.fromString(unmarked.id()))).isEmpty();
		assertThat(catalog.findByName(unmarked.name())).isEmpty();
		assertThat(catalog.findById(UUID.fromString(defaultRolesId))).isEmpty();
		List<String> names = catalog.all().stream().map(RoleResponse::name).toList();
		assertThat(names).doesNotContain(unmarked.name(), "default-roles-cce", "offline_access");
	}

	@Test
	void allIsAToZAndHasSuperAdminOnceMarked() {
		new SuperAdminRoleRunner(client).run(null);
		Instant now = Instant.now();
		client.createRealmRole("ZZ_" + newName(), RoleCatalog.attributes("Last", null, false, now, now));
		client.createRealmRole("AA_" + newName(), RoleCatalog.attributes("First", null, false, now, now));

		List<String> names = catalog.all().stream().map(RoleResponse::name).toList();

		assertThat(names).contains("SUPER_ADMIN");
		assertThat(names).isSortedAccordingTo(String::compareTo);
	}

	@Test
	void unknownIdIsEmpty() {
		assertThat(catalog.findById(UUID.randomUUID())).isEmpty();
	}

	// Keycloak keeps realm roles between tests, so each one gets a name of its own
	private String newName() {
		return "ROLE_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
	}
}
