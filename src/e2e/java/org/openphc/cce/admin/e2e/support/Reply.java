package org.openphc.cce.admin.e2e.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;

/** One HTTP answer: its status and its body as text, readable as JSON. */
public record Reply(int status, String body) {

	private static final ObjectMapper JSON = new ObjectMapper();

	/** The body as JSON; an empty or non-JSON body gives a node where every path() is missing. */
	public JsonNode json() {
		if (body == null || body.isBlank()) {
			return MissingNode.getInstance();
		}
		try {
			return JSON.readTree(body);
		} catch (JsonProcessingException notJson) {
			return MissingNode.getInstance();
		}
	}
}
