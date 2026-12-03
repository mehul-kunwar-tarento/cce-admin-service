package org.openphc.cce.admin.e2e.support;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Values from the repo's .env file (database and Keycloak passwords), so nothing secret is written in the scenarios.
 * Gradle runs the e2e task from the repo root, where .env lives.
 */
public final class LocalEnv {

	private static final Path ENV_FILE = Path.of(".env");

	private static Map<String, String> values;

	private LocalEnv() {
	}

	/** The value of NAME in .env; stops with a clear message when it is missing. */
	public static String get(String name) {
		if (values == null) {
			values = load();
		}
		String value = values.get(name);
		if (value == null || value.isBlank()) {
			throw new IllegalStateException(name + " is missing or empty in .env");
		}
		return value;
	}

	/** Lines like NAME=value; blank lines and # comments are skipped. */
	private static Map<String, String> load() {
		if (!Files.exists(ENV_FILE)) {
			throw new IllegalStateException(".env not found in " + Path.of("").toAbsolutePath()
					+ ". Run: cp .env.example .env  and fill in the values.");
		}
		List<String> lines;
		try {
			lines = Files.readAllLines(ENV_FILE);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}

		Map<String, String> found = new HashMap<>();
		for (String line : lines) {
			String trimmed = line.trim();
			if (trimmed.isEmpty() || trimmed.startsWith("#")) {
				continue;
			}
			int equals = trimmed.indexOf('=');
			if (equals < 0) {
				continue;
			}
			String name = trimmed.substring(0, equals).trim();
			String value = trimmed.substring(equals + 1).trim();
			found.put(name, value);
		}
		return found;
	}
}
