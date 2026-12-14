package org.openphc.cce.admin.bootstrap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.client.KeycloakAdminClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.config.KeycloakProperties;
import org.openphc.cce.admin.support.KeycloakTestContainer;

/** The default menus seeded into a real Keycloak. */
class MenuSeedRunnerTest {

	private final KeycloakAdminClient client = new KeycloakAdminClient(new KeycloakProperties(
			KeycloakTestContainer.baseUrl(), KeycloakTestContainer.REALM, KeycloakTestContainer.CLIENT_ID,
			KeycloakTestContainer.CLIENT_SECRET));
	private final MenuSeedRunner runner = new MenuSeedRunner(client);

	@Test
	void allTwelveAreThereWithTheirAttributes() {
		runner.run(null);

		List<String> names = menuRoles().stream().map(KeycloakRole::name).toList();
		assertThat(names).containsExactlyInAnyOrder("menu:dashboard", "menu:compliance", "menu:facilities",
				"menu:practitioners", "menu:deviations", "menu:patients", "menu:intelligence", "menu:events",
				"menu:ingestion", "menu:exports", "menu:protocol-detail", "menu:patient-detail");
		assertThat(menu("menu:dashboard").attributes()).isEqualTo(Map.of("label", "Dashboard", "path", "/", "icon",
				"ChartBarIcon", "type", "NAV", "sortOrder", "10", "isActive", "true"));
		// A drill-down page: a parent, no icon
		assertThat(menu("menu:protocol-detail").attributes()).isEqualTo(Map.of("label", "Protocol analytics", "path",
				"/compliance/protocols/:id", "type", "DETAIL", "parentKey", "compliance", "sortOrder", "21",
				"isActive", "true"));
	}

	@Test
	void secondRunCreatesNothing() {
		runner.run(null);
		List<KeycloakRole> afterFirst = menuRoles();

		runner.run(null);

		assertThat(menuRoles()).containsExactlyInAnyOrderElementsOf(afterFirst).hasSize(12);
	}

	@Test
	void anEditedMenuStaysEdited() {
		runner.run(null);
		KeycloakRole events = menu("menu:events");
		Map<String, String> edited = new LinkedHashMap<>(events.attributes());
		edited.put("label", "Event stream");
		client.updateClientRoleAttributes(events.id(), edited);

		runner.run(null);

		assertThat(menu("menu:events").attributes()).containsEntry("label", "Event stream");
	}

	@Test
	void aDeletedDefaultMenuComesBack() {
		runner.run(null);
		client.deleteClientRole(menu("menu:ingestion").id());

		runner.run(null);

		assertThat(menu("menu:ingestion").attributes()).containsEntry("label", "Ingestion");
	}

	@Test
	void keycloakDownDoesNotStopTheService() {
		// Nothing listens on port 1, so every call is refused at once
		KeycloakAdminClient unreachable = new KeycloakAdminClient(new KeycloakProperties("http://localhost:1",
				KeycloakTestContainer.REALM, KeycloakTestContainer.CLIENT_ID, KeycloakTestContainer.CLIENT_SECRET));

		assertThatCode(() -> new MenuSeedRunner(unreachable).run(null)).doesNotThrowAnyException();
	}

	// Other tests add their own roles to the same client; only the menus count here
	private List<KeycloakRole> menuRoles() {
		List<KeycloakRole> menus = new ArrayList<>();
		for (KeycloakRole role : client.listClientRoles()) {
			if (role.name().startsWith(MenuSeedRunner.MENU_PREFIX)) {
				menus.add(role);
			}
		}
		return menus;
	}

	private KeycloakRole menu(String name) {
		for (KeycloakRole role : menuRoles()) {
			if (role.name().equals(name)) {
				return role;
			}
		}
		throw new AssertionError("no client role " + name);
	}
}
