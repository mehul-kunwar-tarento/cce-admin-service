package org.openphc.cce.admin.bootstrap;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.openphc.cce.admin.bootstrap.DefaultMenus.DefaultMenu;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * On every start, creates the default menus that Keycloak doesn't have yet, as roles of this service's client
 * named "menu:<key>". A menu that is already there is never changed, so a restart doesn't undo an admin's edit.
 * Never stops the service: if Keycloak can't be reached the failure is logged and the next start tries again.
 * On unless cce.keycloak.seed-keycloak is false; the Spring tests turn it off, because they replace Keycloak with a
 * mock that must see only the calls of the test itself.
 */
@Component
@ConditionalOnProperty(name = "cce.keycloak.seed-keycloak", havingValue = "true", matchIfMissing = true)
public class MenuSeedRunner implements ApplicationRunner {

	/** Client roles that are menus have this in front of the menu's key. */
	public static final String MENU_PREFIX = "menu:";

	private static final Logger log = LoggerFactory.getLogger(MenuSeedRunner.class);

	private final KeycloakClient keycloakClient;

	public MenuSeedRunner(KeycloakClient keycloakClient) {
		this.keycloakClient = keycloakClient;
	}

	@Override
	public void run(ApplicationArguments args) {
		// Missing menus must not take the service down: every failure is logged and startup goes on
		try {
			seed();
		} catch (RuntimeException e) {
			log.error("Default menus not seeded: {}; check that Keycloak is running, then restart", e.getMessage(), e);
		}
	}

	private void seed() {
		Set<String> existing = new HashSet<>();
		for (KeycloakRole role : keycloakClient.listClientRoles()) {
			existing.add(role.name());
		}

		int created = 0;
		for (DefaultMenu menu : DefaultMenus.ALL) {
			String roleName = MENU_PREFIX + menu.key();
			if (!existing.contains(roleName)) {
				keycloakClient.createClientRole(roleName, attributes(menu));
				created = created + 1;
			}
		}
		int alreadyThere = DefaultMenus.ALL.size() - created;
		log.info("menus seeded: created {}, already there {}", created, alreadyThere);
	}

	private Map<String, String> attributes(DefaultMenu menu) {
		Map<String, String> attributes = new LinkedHashMap<>();
		attributes.put("label", menu.label());
		attributes.put("path", menu.path());
		// A menu without an icon or parent has no such attribute at all
		if (menu.icon() != null) {
			attributes.put("icon", menu.icon());
		}
		attributes.put("type", menu.type());
		if (menu.parentKey() != null) {
			attributes.put("parentKey", menu.parentKey());
		}
		attributes.put("sortOrder", String.valueOf(menu.sortOrder()));
		attributes.put("isActive", "true");
		return attributes;
	}
}
