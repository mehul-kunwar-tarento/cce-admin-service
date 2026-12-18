package org.openphc.cce.admin.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.openphc.cce.admin.audit.AuditAction;
import org.openphc.cce.admin.audit.AuditWriter;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakException;
import org.openphc.cce.admin.dto.MenuSnapshot;
import org.openphc.cce.admin.dto.RoleResponse;
import org.openphc.cce.admin.dto.RoleMenuItem;
import org.openphc.cce.admin.dto.RoleMenusRequest;
import org.openphc.cce.admin.dto.RoleMenusResponse;
import org.openphc.cce.admin.dto.RoleMenusSnapshot;
import org.openphc.cce.admin.entity.MenuType;
import org.openphc.cce.admin.error.ApiException;
import org.openphc.cce.admin.error.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Which menus a role sees: the menu roles inside the role's Keycloak realm role. No gateway call: what a console
 * shows is not an access rule.
 */
@Service
public class RoleMenuService {

	private static final Logger log = LoggerFactory.getLogger(RoleMenuService.class);

	private static final String ENTITY_TYPE = "ROLE";

	private final RoleCatalog roleCatalog;
	private final RoleLock roleLock;
	private final KeycloakClient keycloakClient;
	private final MenuCatalog menuCatalog;
	private final AuditWriter auditWriter;

	public RoleMenuService(RoleCatalog roleCatalog, RoleLock roleLock, KeycloakClient keycloakClient,
			MenuCatalog menuCatalog, AuditWriter auditWriter) {
		this.roleCatalog = roleCatalog;
		this.roleLock = roleLock;
		this.keycloakClient = keycloakClient;
		this.menuCatalog = menuCatalog;
		this.auditWriter = auditWriter;
	}

	public List<RoleMenuItem> get(UUID roleId) {
		if (roleCatalog.findById(roleId).isEmpty()) {
			throw RoleService.notFound(roleId);
		}
		return items(menusOf(roleId, menuCatalog.all()));
	}

	/**
	 * Replaces the role's menus with the given set. Every check runs before anything is written. The role's row
	 * stays locked until the end, so a second save of the same role (e.g. a double click) waits, then sees the
	 * saved set.
	 */
	@Transactional
	public RoleMenusResponse put(UUID roleId, RoleMenusRequest request) {
		roleLock.lock(roleId);
		Optional<RoleResponse> found = roleCatalog.findById(roleId);
		if (found.isEmpty()) {
			throw RoleService.notFound(roleId);
		}
		RoleResponse role = found.get();
		// Before the menu ids: nothing about a system role may change, so a bad id is not worth naming
		if (role.isSystem()) {
			throw RoleService.systemRole(role.name());
		}
		List<MenuSnapshot> menus = menuCatalog.all();
		// The same id twice counts once
		Set<UUID> wanted = new HashSet<>(request.menuIds());
		checkMenusExist(menus, wanted);

		List<MenuSnapshot> current = menusOf(roleId, menus);
		Set<UUID> currentIds = new HashSet<>();
		for (MenuSnapshot menu : current) {
			currentIds.add(menu.id());
		}
		List<MenuSnapshot> saved = current;
		// The same set as now: nothing to save and nothing to audit
		if (!wanted.equals(currentIds)) {
			saveDifference(roleId, currentIds, wanted);
			saved = menusOf(roleId, menus);
			// In this method's own transaction, not one of its own: while this request holds the role's lock, the
			// requests waiting for it each hold a database connection, and a second one for the audit row may
			// never come free
			auditWriter.record(AuditAction.ROLE_MENUS_UPDATED, ENTITY_TYPE, roleId.toString(),
					new RoleMenusSnapshot(keys(current)), new RoleMenusSnapshot(keys(saved)));
		}
		List<RoleMenuItem> items = items(saved);
		return new RoleMenusResponse(items, warningsFor(saved, menus));
	}

	/** The menus inside the realm role, in sidebar order. */
	private List<MenuSnapshot> menusOf(UUID roleId, List<MenuSnapshot> menus) {
		Set<String> ids = new HashSet<>(keycloakClient.listCompositeClientRoleIds(roleId.toString()));
		List<MenuSnapshot> result = new ArrayList<>();
		// menus is in sidebar order, so the result is too
		for (MenuSnapshot menu : menus) {
			if (ids.contains(menu.id().toString())) {
				result.add(menu);
			}
		}
		return result;
	}

	/** Adds the new menus first, then takes out the ones no longer wanted. */
	private void saveDifference(UUID roleId, Set<UUID> current, Set<UUID> wanted) {
		List<String> added = new ArrayList<>();
		for (UUID menuId : wanted) {
			if (!current.contains(menuId)) {
				added.add(menuId.toString());
			}
		}
		List<String> removed = new ArrayList<>();
		for (UUID menuId : current) {
			if (!wanted.contains(menuId)) {
				removed.add(menuId.toString());
			}
		}

		if (!added.isEmpty()) {
			keycloakClient.addComposites(roleId.toString(), added);
		}
		if (!removed.isEmpty()) {
			try {
				keycloakClient.removeComposites(roleId.toString(), removed);
			} catch (KeycloakException e) {
				log.warn("Menus of role {} only partly saved: added {}, removing {} failed: {}", roleId, added, removed,
						e.getMessage());
				String message = "Menus only partly saved: the new menus were added, but taking out the old ones"
						+ " failed. Save the same list again.";
				if (added.isEmpty()) {
					message = "Menus not changed: taking out the old ones failed. Save the same list again.";
				}
				throw new ApiException(HttpStatus.BAD_GATEWAY, ErrorCode.KEYCLOAK_SYNC_FAILED, message);
			}
		}
	}

	private List<RoleMenuItem> items(List<MenuSnapshot> menus) {
		List<RoleMenuItem> items = new ArrayList<>();
		for (MenuSnapshot menu : menus) {
			items.add(RoleMenuItem.from(menu));
		}
		return items;
	}

	private List<String> keys(List<MenuSnapshot> menus) {
		List<String> keys = new ArrayList<>();
		for (MenuSnapshot menu : menus) {
			keys.add(menu.key());
		}
		Collections.sort(keys);
		return keys;
	}

	/**
	 * One warning per DETAIL whose NAV parent is not in the list. It is saved anyway: a user who also holds a
	 * role that gives the parent still gets it.
	 */
	private List<String> warningsFor(List<MenuSnapshot> saved, List<MenuSnapshot> menus) {
		Set<UUID> ids = new HashSet<>();
		for (MenuSnapshot menu : saved) {
			ids.add(menu.id());
		}
		List<String> warnings = new ArrayList<>();
		for (MenuSnapshot menu : saved) {
			if (menu.type() == MenuType.DETAIL && !ids.contains(menu.parentId())) {
				String parentKey = MenuCatalog.findById(menus, menu.parentId()).key();
				warnings.add("DETAIL '" + menu.key() + "' given without its parent '" + parentKey
						+ "'; users get it only if another of their roles gives '" + parentKey + "'.");
			}
		}
		return warnings;
	}

	/** 400 naming every id that is not a menu, sorted so the message is the same every time. */
	private void checkMenusExist(List<MenuSnapshot> menus, Set<UUID> wanted) {
		List<String> unknown = new ArrayList<>();
		for (UUID id : wanted) {
			if (MenuCatalog.findById(menus, id) == null) {
				unknown.add(id.toString());
			}
		}
		if (!unknown.isEmpty()) {
			Collections.sort(unknown);
			throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR,
					"Unknown menu id(s): " + String.join(", ", unknown) + ". Nothing was changed.");
		}
	}
}
