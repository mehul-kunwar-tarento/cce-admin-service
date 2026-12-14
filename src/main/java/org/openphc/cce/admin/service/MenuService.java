package org.openphc.cce.admin.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.openphc.cce.admin.audit.AuditAction;
import org.openphc.cce.admin.audit.AuditWriter;
import org.openphc.cce.admin.bootstrap.MenuSeedRunner;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakConflictException;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.dto.DeletedMenu;
import org.openphc.cce.admin.dto.MenuRequest;
import org.openphc.cce.admin.dto.MenuResponse;
import org.openphc.cce.admin.dto.MenuSnapshot;
import org.openphc.cce.admin.entity.MenuType;
import org.openphc.cce.admin.entity.Role;
import org.openphc.cce.admin.error.ApiException;
import org.openphc.cce.admin.error.ErrorCode;
import org.openphc.cce.admin.repository.RoleRepository;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/**
 * The menu catalog: read as a tree, create, change and delete. Each menu is a role of this service's Keycloak
 * client named "menu:<key>", its fields kept as role attributes; a DETAIL menu's parent is kept by key.
 */
@Service
public class MenuService {

	private static final String ENTITY_TYPE = "MENU";

	// Attribute names on a menu's Keycloak role
	private static final String LABEL = "label";
	private static final String PATH = "path";
	private static final String ICON = "icon";
	private static final String TYPE = "type";
	private static final String PARENT_KEY = "parentKey";
	private static final String SORT_ORDER = "sortOrder";
	private static final String IS_ACTIVE = "isActive";

	// Sidebar order: sortOrder, then key when two are equal
	private static final Comparator<MenuSnapshot> SIDEBAR_ORDER = Comparator.comparingInt(MenuSnapshot::sortOrder)
			.thenComparing(MenuSnapshot::key);

	private final KeycloakClient keycloakClient;
	private final RoleRepository roleRepository;
	private final AuditWriter auditWriter;

	public MenuService(KeycloakClient keycloakClient, RoleRepository roleRepository, AuditWriter auditWriter) {
		this.keycloakClient = keycloakClient;
		this.roleRepository = roleRepository;
		this.auditWriter = auditWriter;
	}

	/** Every menu, inactive ones included: NAV menus in order, each with its DETAIL menus as children. */
	public List<MenuResponse> getTree() {
		// Sorted, so every list below comes out in sidebar order
		List<MenuSnapshot> menus = allMenus();

		List<MenuResponse> navNodes = new ArrayList<>();
		Map<UUID, MenuResponse> navById = new HashMap<>();
		for (MenuSnapshot menu : menus) {
			if (menu.type() == MenuType.NAV) {
				MenuResponse node = MenuResponse.from(menu);
				navNodes.add(node);
				navById.put(menu.id(), node);
			}
		}

		for (MenuSnapshot menu : menus) {
			if (menu.type() == MenuType.DETAIL) {
				MenuResponse parent = navById.get(menu.parentId());
				if (parent == null) {
					// The create and edit rules never allow this; show it at the top rather than hide it
					navNodes.add(MenuResponse.from(menu));
				} else {
					parent.children().add(MenuResponse.from(menu));
				}
			}
		}
		return navNodes;
	}

	/** Creates the menu in Keycloak, then writes its audit row. */
	public MenuResponse create(MenuRequest request) {
		List<MenuSnapshot> menus = allMenus();
		if (findByKey(menus, request.key()) != null) {
			throw duplicateKey(request.key());
		}
		MenuType type = MenuType.valueOf(request.type());
		String parentKey = checkParent(menus, type, request.parentId());

		String icon = emptyToNull(request.icon());
		boolean isActive = activeOrDefault(request.isActive());
		KeycloakRole created;
		try {
			created = keycloakClient.createClientRole(MenuSeedRunner.MENU_PREFIX + request.key(),
					attributes(request.label(), request.path(), icon, type, parentKey, request.sortOrder(), isActive));
		} catch (KeycloakConflictException e) {
			// Another request created the same key between the check above and this call
			throw duplicateKey(request.key());
		}

		MenuSnapshot menu = new MenuSnapshot(UUID.fromString(created.id()), request.key(), request.label(),
				request.path(), icon, type, request.parentId(), request.sortOrder(), isActive);
		auditWriter.recordAfterKeycloak(AuditAction.MENU_CREATED, ENTITY_TYPE, menu.id().toString(), null, menu);
		return MenuResponse.from(menu);
	}

	/**
	 * Replaces a menu with the complete new version in the request. Every check only reads; nothing is written
	 * until all pass. The same values as now write nothing and no audit row.
	 */
	public MenuResponse update(UUID id, MenuRequest request) {
		List<MenuSnapshot> menus = allMenus();
		MenuSnapshot before = findById(menus, id);
		if (before == null) {
			throw notFound(id);
		}
		if (!before.key().equals(request.key())) {
			throw invalid("Menu key cannot be changed (consoles find their screens by it). To use a different"
					+ " key, create a new menu. Nothing was changed.");
		}
		// Optional on create, but an edit sends the whole menu: a missing value must not quietly show a hidden menu
		if (request.isActive() == null) {
			throw invalid("Invalid request: isActive must not be null.");
		}
		// Before the parent rules: a NAV pointing at itself would pass them as "a NAV parent"
		if (id.equals(request.parentId())) {
			throw invalid("A menu cannot be its own parent.");
		}
		MenuType type = MenuType.valueOf(request.type());
		String parentKey = checkParent(menus, type, request.parentId());
		if (type == MenuType.DETAIL && hasChildren(menus, id)) {
			throw invalid("'" + before.key() + "' has DETAIL menus under it, so it can't become a DETAIL."
					+ " Move or delete them first. Nothing was changed.");
		}

		String icon = emptyToNull(request.icon());
		MenuSnapshot after = new MenuSnapshot(id, before.key(), request.label(), request.path(), icon, type,
				request.parentId(), request.sortOrder(), request.isActive());
		if (after.equals(before)) {
			// Same values as now: nothing to save and nothing to audit
			return MenuResponse.from(before);
		}

		keycloakClient.updateClientRoleAttributes(id.toString(),
				attributes(after.label(), after.path(), icon, type, parentKey, after.sortOrder(), after.isActive()));
		auditWriter.recordAfterKeycloak(AuditAction.MENU_UPDATED, ENTITY_TYPE, id.toString(), before, after);
		return MenuResponse.from(after);
	}

	/**
	 * Deletes a menu; Keycloak also takes it out of every role that had it. A NAV with DETAIL menus under it is
	 * refused.
	 */
	public void delete(UUID id) {
		List<MenuSnapshot> menus = allMenus();
		MenuSnapshot menu = findById(menus, id);
		if (menu == null) {
			throw notFound(id);
		}
		// Only a NAV can have children, so this is the "NAV with DETAIL menus" case
		if (hasChildren(menus, id)) {
			throw invalid("'" + menu.key() + "' still has DETAIL menus under it. Delete or move its DETAIL menus"
					+ " first. Nothing was deleted.");
		}

		DeletedMenu before = new DeletedMenu(menu, rolesWithMenu(id));
		keycloakClient.deleteClientRole(id.toString());
		auditWriter.recordAfterKeycloak(AuditAction.MENU_DELETED, ENTITY_TYPE, id.toString(), before, null);
	}

	/** Every menu in Keycloak, in sidebar order. Roles of this client that aren't menus are left out. */
	private List<MenuSnapshot> allMenus() {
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

	/** A menu's fields as role attributes. A menu without an icon or parent has no such attribute at all. */
	private Map<String, String> attributes(String label, String path, String icon, MenuType type, String parentKey,
			int sortOrder, boolean isActive) {
		Map<String, String> attributes = new LinkedHashMap<>();
		attributes.put(LABEL, label);
		attributes.put(PATH, path);
		if (icon != null) {
			attributes.put(ICON, icon);
		}
		attributes.put(TYPE, type.name());
		if (parentKey != null) {
			attributes.put(PARENT_KEY, parentKey);
		}
		attributes.put(SORT_ORDER, String.valueOf(sortOrder));
		attributes.put(IS_ACTIVE, String.valueOf(isActive));
		return attributes;
	}

	/** NAV has no parent; DETAIL has a parent that exists and is a NAV. Returns the parent's key, or null. */
	private String checkParent(List<MenuSnapshot> menus, MenuType type, UUID parentId) {
		if (type == MenuType.NAV) {
			if (parentId != null) {
				throw invalid("A NAV menu has no parent; leave parentId empty.");
			}
			return null;
		}

		if (parentId == null) {
			throw invalid("A DETAIL menu needs a NAV parent in parentId.");
		}
		MenuSnapshot parent = findById(menus, parentId);
		if (parent == null) {
			throw invalid("parentId " + parentId + " is not a menu.");
		}
		if (parent.type() != MenuType.NAV) {
			throw invalid("The parent of a DETAIL menu must be a NAV menu; '" + parent.key() + "' is a DETAIL.");
		}
		return parent.key();
	}

	/**
	 * Ids of the roles whose realm role contains this menu, for the audit row. Roles are still kept in our
	 * database, and each one's realm role in Keycloak has the same name.
	 */
	private List<UUID> rolesWithMenu(UUID menuId) {
		List<UUID> roleIds = new ArrayList<>();
		for (Role role : roleRepository.findAll(Sort.by("id"))) {
			Optional<KeycloakRole> realmRole = keycloakClient.findRealmRoleByName(role.getName());
			// A role whose realm role isn't in Keycloak yet (sync not done) can't contain the menu
			if (realmRole.isPresent()) {
				List<String> menuIds = keycloakClient.listCompositeClientRoleIds(realmRole.get().id());
				if (menuIds.contains(menuId.toString())) {
					roleIds.add(role.getId());
				}
			}
		}
		return roleIds;
	}

	private boolean hasChildren(List<MenuSnapshot> menus, UUID id) {
		for (MenuSnapshot menu : menus) {
			if (id.equals(menu.parentId())) {
				return true;
			}
		}
		return false;
	}

	private MenuSnapshot findById(List<MenuSnapshot> menus, UUID id) {
		for (MenuSnapshot menu : menus) {
			if (menu.id().equals(id)) {
				return menu;
			}
		}
		return null;
	}

	private MenuSnapshot findByKey(List<MenuSnapshot> menus, String key) {
		for (MenuSnapshot menu : menus) {
			if (menu.key().equals(key)) {
				return menu;
			}
		}
		return null;
	}

	/** A blank optional icon means no icon. */
	private String emptyToNull(String icon) {
		if (icon == null || icon.isBlank()) {
			return null;
		}
		return icon;
	}

	/** isActive left out of a new menu means active. */
	private boolean activeOrDefault(Boolean isActive) {
		if (isActive == null) {
			return true;
		}
		return isActive;
	}

	private ApiException notFound(UUID id) {
		return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.MENU_NOT_FOUND, "No menu with id " + id + ".");
	}

	private ApiException duplicateKey(String key) {
		return new ApiException(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_MENU_KEY,
				"A menu with key '" + key + "' already exists.");
	}

	private ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, message);
	}
}
