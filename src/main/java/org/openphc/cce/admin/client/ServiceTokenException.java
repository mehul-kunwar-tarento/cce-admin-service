package org.openphc.cce.admin.client;

/** Keycloak gave this service no token; the message is the reason. */
public class ServiceTokenException extends RuntimeException {

	public ServiceTokenException(String reason) {
		super(reason);
	}
}
