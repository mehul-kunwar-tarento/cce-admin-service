package org.openphc.cce.admin.service;

import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Makes saves of the same role wait for each other, so a double click saves once. Roles are kept in Keycloak,
 * which has no locks, so the lock is a Postgres advisory lock: a lock on a number, here one made from the role's
 * id, held until the caller's transaction ends.
 */
@Component
public class RoleLock {

	private final JdbcTemplate jdbc;

	public RoleLock(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	/**
	 * Waits until no other transaction holds this role's lock, then holds it until the caller's transaction
	 * commits or rolls back. Without a transaction it throws, since the lock would end at once.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void lock(UUID roleId) {
		jdbc.queryForObject("SELECT pg_advisory_xact_lock(?)", Object.class, lockNumber(roleId));
	}

	/**
	 * The lock takes one 64-bit number; a UUID is two. Mixing both halves keeps every bit of the id in play. Two
	 * roles sharing a number is very unlikely, and would only make one wait for the other.
	 */
	static long lockNumber(UUID roleId) {
		return roleId.getMostSignificantBits() ^ roleId.getLeastSignificantBits();
	}
}
