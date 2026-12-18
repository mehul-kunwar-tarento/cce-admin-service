package org.openphc.cce.admin.dto;

import java.util.UUID;

/** One role of a user, as replies show it. */
public record UserRoleItem(UUID id, String name, String displayName) {

	public static UserRoleItem of(RoleResponse role) {
		return new UserRoleItem(role.id(), role.name(), role.displayName());
	}
}
