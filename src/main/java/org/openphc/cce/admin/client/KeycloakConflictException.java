package org.openphc.cce.admin.client;

/** Keycloak already has an account with this username or email, or a role with this name. */
public class KeycloakConflictException extends KeycloakException {

	public KeycloakConflictException(String prefix, String reason) {
		super(prefix, reason, null);
	}
}
