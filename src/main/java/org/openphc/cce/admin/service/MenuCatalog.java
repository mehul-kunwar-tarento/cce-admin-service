package org.openphc.cce.admin.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.openphc.cce.admin.bootstrap.MenuSeedRunner;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.dto.MenuSnapshot;
import org.openphc.cce.admin.entity.MenuType;
import org.springframework.stereotype.Component;

/**
 * Reads the menus from Keycloak. Each menu is a role of this service's client named "menu:<key>", its fields
 * kept as role attributes; a DETAIL menu's parent is kept by key.
 */
@Component
public class MenuCatalog {

	// Attribute names on a menu's Keycloak role
	static final String LABEL = "label";
	static final String PATH = "path";
	static final String ICON = "icon";
	static final String TYPE = "type";
	static final String PARENT_KEY = "parentKey";
	static final String SORT_ORDER = "sortOrder";
	static final String IS_ACTIVE = "isActive";

	// Sidebar order: sortOrder, then key when two are equal
	private static final Comparator<MenuSnapshot> SIDEBAR_ORDER = Comparator.comparingInt(MenuSnapshot::sortOrder)
			.thenComparing(MenuSnapshot::key);

	private final KeycloakClient keycloakClient;

	public MenuCatalog(KeycloakClient keycloakClient) {
		this.keycloakClient = keycloakClient;
	}

	/** Every menu, in sidebar order. Roles of this client that aren't menus are left out. */
	public List<MenuSnapshot> all() {
		List<KeycloakRole> menuRoles = new ArrayList<>();
		for (KeycloakRole role : keycloakClient.listClientRoles()) {
			if (role.name().startsWith(MenuSeedRunner.MENU_PREFIX)) {
				menuRoles.add(role);
			}
		}

		// A DETAIL keeps its parent's key; the API shows the parent's id
		Map<String, UUID> idByKey = new HashMap<>();
		for (KeycloakRole role : menuRoles) {
			idByKey.put(keyOf(role), UUID.fromString(role.id()));
		}

		List<MenuSnapshot> menus = new ArrayList<>();
		for (KeycloakRole role : menuRoles) {
			menus.add(toMenu(role, idByKey));
		}
		menus.sort(SIDEBAR_ORDER);
		return menus;
	}

	/** The menu with this id in the list; null if there is none. */
	public static MenuSnapshot findById(List<MenuSnapshot> menus, UUID id) {
		for (MenuSnapshot menu : menus) {
			if (menu.id().equals(id)) {
				return menu;
			}
		}
		return null;
	}

	private MenuSnapshot toMenu(KeycloakRole role, Map<String, UUID> idByKey) {
		Map<String, String> attributes = role.attributes();
		UUID parentId = null;
		String parentKey = attributes.get(PARENT_KEY);
		if (parentKey != null) {
			parentId = idByKey.get(parentKey);
		}
		return new MenuSnapshot(UUID.fromString(role.id()), keyOf(role), attributes.get(LABEL), attributes.get(PATH),
				attributes.get(ICON), MenuType.valueOf(attributes.get(TYPE)), parentId,
				Integer.parseInt(attributes.get(SORT_ORDER)), Boolean.parseBoolean(attributes.get(IS_ACTIVE)));
	}

	private String keyOf(KeycloakRole role) {
		return role.name().substring(MenuSeedRunner.MENU_PREFIX.length());
	}
}
