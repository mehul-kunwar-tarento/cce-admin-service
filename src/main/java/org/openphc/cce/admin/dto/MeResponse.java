package org.openphc.cce.admin.dto;

import java.util.List;
import java.util.UUID;

import org.openphc.cce.admin.entity.User;

/** The caller's own profile, for a console header. Roles are names, A to Z; empty if none. */
public record MeResponse(
		UUID id,
		String username,
		String email,
		String firstName,
		String lastName,
		List<String> roles,
		String facilityScope) {

	public static MeResponse of(User user, List<String> roles) {
		return new MeResponse(user.getId(), user.getUsername(), user.getEmail(), user.getFirstName(),
				user.getLastName(), roles, user.getFacilityScope());
	}
}
