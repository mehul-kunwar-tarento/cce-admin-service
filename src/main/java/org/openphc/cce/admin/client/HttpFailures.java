package org.openphc.cce.admin.client;

import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;

/** Tells what went wrong when an HTTP call got no answer: the cause is often wrapped several layers deep. */
final class HttpFailures {

	private HttpFailures() {
	}

	static boolean hasCause(Throwable e, Class<? extends Throwable> type) {
		Throwable cause = e;
		while (cause != null) {
			if (type.isInstance(cause)) {
				return true;
			}
			cause = cause.getCause();
		}
		return false;
	}

	static boolean isTimeout(Throwable e) {
		if (hasCause(e, HttpTimeoutException.class)) {
			return true;
		}
		return hasCause(e, SocketTimeoutException.class);
	}
}
