package org.openphc.cce.admin.dto;

import java.util.Locale;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * One row of PUT /roles/{id}/permissions. Typing noise is cleaned first (spaces, a lower-case method, a blank
 * note), so the checks below and every comparison see one form. A permissionName sent in a row is ignored:
 * rows are always stored under the role's own name.
 */
public record PermissionRow(
		@NotBlank @Pattern(regexp = "GET|POST|PUT|PATCH|DELETE",
				message = "must be one of GET, POST, PUT, PATCH, DELETE") String httpMethod,
		@NotBlank @Pattern(regexp = "/.*", message = "must start with /") @Size(max = 512) String uriPattern,
		String description,
		@Size(max = 255) String resourceCategory) {

	// Runs while the record is built, so the checks above already see the cleaned values
	public PermissionRow {
		httpMethod = trimAndUppercase(httpMethod);
		uriPattern = trim(uriPattern);
		description = blankToNull(description);
		resourceCategory = blankToNull(resourceCategory);
	}

	// Locale.ROOT: the same result whatever language the server is set to
	private static String trimAndUppercase(String text) {
		if (text == null) {
			return null;
		}
		return text.trim().toUpperCase(Locale.ROOT);
	}

	private static String trim(String text) {
		if (text == null) {
			return null;
		}
		return text.trim();
	}

	/** A blank optional note means none. */
	private static String blankToNull(String text) {
		if (text == null || text.isBlank()) {
			return null;
		}
		return text;
	}
}
