package org.openphc.cce.admin.controller;

import java.util.List;
import java.util.UUID;

import org.openphc.cce.admin.api.ApiResponse;
import org.openphc.cce.admin.dto.PermissionSnapshot;
import org.openphc.cce.admin.dto.RolePermissionsRequest;
import org.openphc.cce.admin.service.RolePermissionService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;

/** /admin/v1/roles/{id}/permissions and /sync: which API calls the gateway lets a role make. */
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

	@PutMapping("/admin/v1/roles/{id}/permissions")
	public ApiResponse<List<PermissionSnapshot>> put(@PathVariable UUID id,
			@Valid @RequestBody RolePermissionsRequest request) {
		return ApiResponse.of(rolePermissionService.put(id, request));
	}

	@PostMapping("/admin/v1/roles/{id}/sync")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void sync(@PathVariable UUID id) {
		rolePermissionService.sync(id);
	}
}
