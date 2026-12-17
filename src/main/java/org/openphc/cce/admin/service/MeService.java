package org.openphc.cce.admin.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.dto.MeResponse;
import org.openphc.cce.admin.dto.MenuNode;
import org.openphc.cce.admin.dto.MenuSnapshot;
import org.openphc.cce.admin.entity.MenuType;
import org.openphc.cce.admin.entity.User;
import org.openphc.cce.admin.repository.UserRepository;
import org.openphc.cce.admin.repository.UserRoleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The caller's own profile and sidebar. Roles are read from the database, not the token, so a role
 * change shows on the caller's next request without a new token. Read-only: no audit, no Keycloak.
 */
@Service
public class MeService {

	private final UserRepository userRepository;
	private final UserRoleRepository userRoleRepository;
	private final KeycloakClient keycloakClient;
	private final MenuCatalog menuCatalog;

	public MeService(UserRepository userRepository, UserRoleRepository userRoleRepository,
			KeycloakClient keycloakClient, MenuCatalog menuCatalog) {
		this.userRepository = userRepository;
		this.userRoleRepository = userRoleRepository;
		this.keycloakClient = keycloakClient;
		this.menuCatalog = menuCatalog;
	}

	@Transactional(readOnly = true)
	public MeResponse me(UUID userId) {
		// The security filter found this user moments ago, and users are never deleted
		User user = userRepository.findById(userId).get();
		List<String> roles = userRoleRepository.findRoleNamesOfUser(userId);
		return MeResponse.of(user, roles);
	}

	/**
	 * The sidebar for all the caller's roles together. Inactive menus are left out, and so is a DETAIL
	 * whose NAV parent is not in the result: a DETAIL page has no sidebar entry of its own.
	 */
	@Transactional(readOnly = true)
	public List<MenuNode> menus(UUID userId) {
		// The menus inside the realm roles of the caller's roles; one given by two roles counts once
		Set<String> givenIds = new HashSet<>();
		for (String roleName : userRoleRepository.findRoleNamesOfUser(userId)) {
			Optional<KeycloakRole> realmRole = keycloakClient.findRealmRoleByName(roleName);
			// A role not in Keycloak yet (its gateway sync hasn't worked) gives no menus
			if (realmRole.isPresent()) {
				givenIds.addAll(keycloakClient.listCompositeClientRoleIds(realmRole.get().id()));
			}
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
}
