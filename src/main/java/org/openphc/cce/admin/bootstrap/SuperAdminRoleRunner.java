package org.openphc.cce.admin.bootstrap;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.service.RoleCatalog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * On every start, marks Keycloak's SUPER_ADMIN realm role as this service's system role (cceAdmin, isSystem,
 * display name), once. A role already marked is never changed. Never stops the service: a missing role or an
 * unreachable Keycloak is logged and the next start tries again. Off together with the menu seed.
 */
@Component
@ConditionalOnProperty(name = "cce.keycloak.seed-keycloak", havingValue = "true", matchIfMissing = true)
public class SuperAdminRoleRunner implements ApplicationRunner {

	public static final String SUPER_ADMIN = "SUPER_ADMIN";

	private static final Logger log = LoggerFactory.getLogger(SuperAdminRoleRunner.class);

	private final KeycloakClient keycloakClient;

	public SuperAdminRoleRunner(KeycloakClient keycloakClient) {
		this.keycloakClient = keycloakClient;
	}

	@Override
	public void run(ApplicationArguments args) {
		try {
			markIfNeeded();
		} catch (RuntimeException e) {
			log.error("{} not marked as the system role: {}; check that Keycloak is running, then restart", SUPER_ADMIN,
					e.getMessage(), e);
		}
	}

	private void markIfNeeded() {
		Optional<KeycloakRole> found = keycloakClient.findRealmRoleByName(SUPER_ADMIN);
		if (found.isEmpty()) {
			// The gateway sync creates it from the SUPER_ADMIN permission rows; a later start marks it
			log.error("{} not marked as the system role: Keycloak has no realm role {} yet; run the gateway sync or"
					+ " create it, then restart", SUPER_ADMIN, SUPER_ADMIN);
			return;
		}
		KeycloakRole role = found.get();
		if ("true".equals(role.attributes().get("cceAdmin"))) {
			return;
		}

		// The database keeps microseconds elsewhere; the same precision here keeps every date alike
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		// Attributes someone else put on the role stay
		Map<String, String> attributes = new LinkedHashMap<>(role.attributes());
		attributes.putAll(RoleCatalog.attributes("Super Admin", "Full access to the admin API.", true, now, now));
		keycloakClient.updateRealmRoleAttributes(role.id(), attributes);
		log.info("{} marked as the system role", SUPER_ADMIN);
	}
}
