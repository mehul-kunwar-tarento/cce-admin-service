package org.openphc.cce.admin.repository;

import java.util.List;
import java.util.UUID;

import org.openphc.cce.admin.entity.UserRole;
import org.openphc.cce.admin.entity.UserRoleId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRoleRepository extends JpaRepository<UserRole, UserRoleId> {

	/** Whether any user holds the role, whatever the user's status. */
	boolean existsByRoleId(UUID roleId);

	/** The roles a user holds, as links. */
	List<UserRole> findByUserId(UUID userId);

	/** The names of the roles a user holds, A to Z. */
	@Query("SELECT r.name FROM UserRole ur, Role r WHERE ur.roleId = r.id AND ur.userId = :userId ORDER BY r.name")
	List<String> findRoleNamesOfUser(@Param("userId") UUID userId);
}
