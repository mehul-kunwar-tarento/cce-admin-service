package org.openphc.cce.admin.service;

import java.util.List;
import java.util.UUID;

import org.openphc.cce.admin.dto.MeResponse;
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

	public MeService(UserRepository userRepository, UserRoleRepository userRoleRepository) {
		this.userRepository = userRepository;
		this.userRoleRepository = userRoleRepository;
	}

	@Transactional(readOnly = true)
	public MeResponse me(UUID userId) {
		// The security filter found this user moments ago, and users are never deleted
		User user = userRepository.findById(userId).get();
		List<String> roles = userRoleRepository.findRoleNamesOfUser(userId);
		return MeResponse.of(user, roles);
	}
}
