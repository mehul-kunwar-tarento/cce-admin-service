package org.openphc.cce.admin.controller;

import java.util.List;
import java.util.UUID;

import org.openphc.cce.admin.api.ApiResponse;
import org.openphc.cce.admin.dto.MeResponse;
import org.openphc.cce.admin.dto.MenuNode;
import org.openphc.cce.admin.security.CurrentUser;
import org.openphc.cce.admin.service.MeService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import jakarta.servlet.http.HttpServletRequest;

/** /admin/v1/me: the caller's own profile and sidebar. */
@RestController
public class MeController {

	private final MeService meService;

	public MeController(MeService meService) {
		this.meService = meService;
	}

	@GetMapping("/admin/v1/me")
	public ApiResponse<MeResponse> me(HttpServletRequest request) {
		UUID callerId = CurrentUser.get(request).id();
		return ApiResponse.of(meService.me(callerId));
	}

	@GetMapping("/admin/v1/me/menus")
	public ApiResponse<List<MenuNode>> menus(HttpServletRequest request) {
		UUID callerId = CurrentUser.get(request).id();
		return ApiResponse.of(meService.menus(callerId));
	}
}
