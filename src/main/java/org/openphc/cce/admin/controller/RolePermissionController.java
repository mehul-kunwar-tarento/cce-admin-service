package org.openphc.cce.admin.controller;

import java.util.List;
import java.util.UUID;

import org.openphc.cce.admin.api.ApiResponse;
import org.openphc.cce.admin.dto.PermissionSnapshot;
import org.openphc.cce.admin.service.RolePermissionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** /admin/v1/roles/{id}/permissions: which API calls the gateway lets a role make. */
@RestController
public class RolePermissionController {

	private final RolePermissionService rolePermissionService;

	public RolePermissionController(RolePermissionService rolePermissionService) {
		this.rolePermissionService = rolePermissionService;
	}

	@GetMapping("/admin/v1/roles/{id}/permissions")
	public ApiResponse<List<PermissionSnapshot>> get(@PathVariable UUID id) {
		return ApiResponse.of(rolePermissionService.get(id));
	}
}
