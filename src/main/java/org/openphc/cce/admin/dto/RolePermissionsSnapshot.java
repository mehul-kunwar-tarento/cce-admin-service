package org.openphc.cce.admin.dto;

import java.util.List;

/** The audit before/after of a role's permissions: its rows, sorted by path, then method. */
public record RolePermissionsSnapshot(
		List<PermissionSnapshot> permissions) {
}
