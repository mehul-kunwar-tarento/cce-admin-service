package org.openphc.cce.admin.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.openphc.cce.admin.dto.RoleResponse;
import org.openphc.cce.admin.error.ApiException;
import org.openphc.cce.admin.error.ErrorCode;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Finds this service's roles by id for the user endpoints: each id once, and every unknown id named in one 400. */
@Component
public class RoleFinder {

	private final RoleCatalog roleCatalog;

	public RoleFinder(RoleCatalog roleCatalog) {
		this.roleCatalog = roleCatalog;
	}

	/**
	 * The roles of these ids, each once, in a list the caller may sort. Unknown ids, and realm roles that are not
	 * this service's → 400 naming every one, ending with the caller's own last words (e.g. "Nothing was created.").
	 */
	public List<RoleResponse> findAll(List<UUID> roleIds, String nothingDone) {
		// A set: the same id twice still means that one role
		Set<UUID> wanted = new LinkedHashSet<>(roleIds);
		List<RoleResponse> found = new ArrayList<>();
		List<String> unknown = new ArrayList<>();
		for (UUID id : wanted) {
			Optional<RoleResponse> role = roleCatalog.findById(id);
			if (role.isPresent()) {
				found.add(role.get());
			} else {
				unknown.add(id.toString());
			}
		}
		if (unknown.isEmpty()) {
			return found;
		}

		// Sorted as text, so the message is the same every time
		Collections.sort(unknown);
		throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR,
				"Unknown role id(s): " + String.join(", ", unknown) + ". " + nothingDone);
	}
}
