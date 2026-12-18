package org.openphc.cce.admin.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.dto.MeResponse;
import org.openphc.cce.admin.dto.MenuNode;
import org.openphc.cce.admin.dto.MenuSnapshot;
import org.openphc.cce.admin.dto.RoleResponse;
import org.openphc.cce.admin.entity.MenuType;
import org.openphc.cce.admin.entity.User;
import org.openphc.cce.admin.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The caller's own profile and sidebar. Roles are read from the caller's realm role mappings in Keycloak, not
 * the token, so a role change shows on the caller's next request without a new token. Read-only: no audit.
 */
@Service
public class MeService {

	private final UserRepository userRepository;
	private final RoleCatalog roleCatalog;
	private final KeycloakClient keycloakClient;
	private final MenuCatalog menuCatalog;

	public MeService(UserRepository userRepository, RoleCatalog roleCatalog, KeycloakClient keycloakClient,
			MenuCatalog menuCatalog) {
		this.userRepository = userRepository;
		this.roleCatalog = roleCatalog;
		this.keycloakClient = keycloakClient;
		this.menuCatalog = menuCatalog;
	}

	@Transactional(readOnly = true)
	public MeResponse me(UUID userId) {
		User user = findUser(userId);
		List<String> roleNames = new ArrayList<>();
		for (RoleResponse role : roleCatalog.heldBy(user.getKeycloakId())) {
			roleNames.add(role.name());
		}
		return MeResponse.of(user, roleNames);
	}

	/**
	 * The sidebar for all the caller's roles together. Inactive menus are left out, and so is a DETAIL
	 * whose NAV parent is not in the result: a DETAIL page has no sidebar entry of its own.
	 */
	@Transactional(readOnly = true)
	public List<MenuNode> menus(UUID userId) {
		User user = findUser(userId);
		// The menus inside the caller's roles; one given by two roles counts once
		Set<String> givenIds = new HashSet<>();
		for (RoleResponse role : roleCatalog.heldBy(user.getKeycloakId())) {
			givenIds.addAll(keycloakClient.listCompositeClientRoleIds(role.id().toString()));
		}
		// Every menu in sidebar order, so every list below comes out in that order
		List<MenuSnapshot> menus = new ArrayList<>();
		for (MenuSnapshot menu : menuCatalog.all()) {
			if (givenIds.contains(menu.id().toString())) {
				menus.add(menu);
			}
		}

		List<MenuNode> navNodes = new ArrayList<>();
		Map<UUID, MenuNode> navById = new HashMap<>();
		for (MenuSnapshot menu : menus) {
			if (menu.type() == MenuType.NAV && menu.isActive()) {
				MenuNode node = MenuNode.from(menu);
				navNodes.add(node);
				navById.put(menu.id(), node);
			}
		}

		for (MenuSnapshot menu : menus) {
			if (menu.type() == MenuType.DETAIL && menu.isActive()) {
				// Missing when the parent was not given or is inactive; then the DETAIL is left out too
				MenuNode parent = navById.get(menu.parentId());
				if (parent != null) {
					parent.children().add(MenuNode.from(menu));
				}
			}
		}
		return navNodes;
	}

	// The security filter found this user moments ago, and users are never deleted
	private User findUser(UUID userId) {
		return userRepository.findById(userId).get();
	}
}
