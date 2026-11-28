package org.openphc.cce.admin.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.openphc.cce.admin.dto.PermissionSnapshot;
import org.openphc.cce.admin.entity.ApiPermission;
import org.openphc.cce.admin.entity.Role;
import org.openphc.cce.admin.repository.ApiPermissionRepository;
import org.openphc.cce.admin.repository.RoleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A role's API permissions: the gateway's rules for which method and path the role may call. */
@Service
public class RolePermissionService {

	private final RoleRepository roleRepository;
	private final ApiPermissionRepository apiPermissionRepository;

	public RolePermissionService(RoleRepository roleRepository, ApiPermissionRepository apiPermissionRepository) {
		this.roleRepository = roleRepository;
		this.apiPermissionRepository = apiPermissionRepository;
	}

	/** The role's rows, oldest first: the order they were saved in. */
	@Transactional(readOnly = true)
	public List<PermissionSnapshot> get(UUID roleId) {
		Optional<Role> found = roleRepository.findById(roleId);
		if (found.isEmpty()) {
			throw RoleService.notFound(roleId);
		}
		return rowsOf(found.get().getName());
	}

	/** Only the rows named after the role; other permission sets in the table are never read. */
	private List<PermissionSnapshot> rowsOf(String roleName) {
		List<PermissionSnapshot> rows = new ArrayList<>();
		for (ApiPermission row : apiPermissionRepository.findByPermissionNameOrderById(roleName)) {
			rows.add(PermissionSnapshot.of(row));
		}
		return rows;
	}
}
