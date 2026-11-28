package org.openphc.cce.admin.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

/**
 * Body of PUT /roles/{id}/permissions: the full new set of rows. A missing list or an empty row is refused
 * here; an empty list passes and is refused later with its own message.
 */
public record RolePermissionsRequest(
		@NotNull List<@NotNull @Valid PermissionRow> permissions) {
}
