package org.openphc.cce.admin.support;

import java.util.LinkedHashMap;
import java.util.Map;

import org.openphc.cce.admin.bootstrap.MenuSeedRunner;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;

/**
 * Test helpers for menus in the shared test Keycloak. Keycloak has no rollback, so a test that needs the default
 * menus calls resetToDefaults() first instead.
 */
public final class KeycloakMenus {

	private KeycloakMenus() {
	}

	/**
	 * Deletes every menu (taking them out of every role too) and seeds the 12 defaults again. Test classes run
	 * one at a time, so no other test sees the menus while this runs.
	 */
	public static void resetToDefaults(KeycloakClient keycloakClient) {
		for (KeycloakRole role : keycloakClient.listClientRoles()) {
			if (role.name().startsWith(MenuSeedRunner.MENU_PREFIX)) {
				keycloakClient.deleteClientRole(role.id());
			}
		}
		new MenuSeedRunner(keycloakClient).run(null);
	}

	/** The menu's Keycloak role; fails the test if there is none. */
	public static KeycloakRole find(KeycloakClient keycloakClient, String key) {
		String name = MenuSeedRunner.MENU_PREFIX + key;
		for (KeycloakRole role : keycloakClient.listClientRoles()) {
			if (role.name().equals(name)) {
				return role;
			}
		}
		throw new AssertionError("no menu " + key + " in Keycloak");
	}

	/** Number of menus in Keycloak. */
	public static int count(KeycloakClient keycloakClient) {
		int count = 0;
		for (KeycloakRole role : keycloakClient.listClientRoles()) {
			if (role.name().startsWith(MenuSeedRunner.MENU_PREFIX)) {
				count = count + 1;
			}
		}
		return count;
	}

	/** Changes one attribute of a menu directly in Keycloak, keeping the others. */
	public static void setAttribute(KeycloakClient keycloakClient, String key, String name, String value) {
		KeycloakRole menu = find(keycloakClient, key);
		Map<String, String> attributes = new LinkedHashMap<>(menu.attributes());
		attributes.put(name, value);
		keycloakClient.updateClientRoleAttributes(menu.id(), attributes);
	}
}
