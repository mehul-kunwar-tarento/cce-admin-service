package org.openphc.cce.admin.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.e2e.support.Api;
import org.openphc.cce.admin.e2e.support.Reply;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * The OpenAPI spec of the running service lists every endpoint of the PRD's endpoint table (Appendix A), and nothing
 * else. Read straight from the service (:8085): the gateway forwards only /admin/**, not /v3/api-docs.
 */
class ApiDocsE2E {

	// The PRD's endpoint table, one line per method + path, base path /admin/v1
	private static final List<String> PRD_ENDPOINTS = List.of(
			"GET /admin/v1/me",
			"GET /admin/v1/me/menus",
			"GET /admin/v1/users",
			"POST /admin/v1/users",
			"GET /admin/v1/users/{id}",
			"PUT /admin/v1/users/{id}",
			"PATCH /admin/v1/users/{id}/status",
			"PUT /admin/v1/users/{id}/roles",
			"POST /admin/v1/users/{id}/reset-password",
			"GET /admin/v1/roles",
			"POST /admin/v1/roles",
			"GET /admin/v1/roles/{id}",
			"PUT /admin/v1/roles/{id}",
			"DELETE /admin/v1/roles/{id}",
			"GET /admin/v1/roles/{id}/menus",
			"PUT /admin/v1/roles/{id}/menus",
			"GET /admin/v1/roles/{id}/permissions",
			"PUT /admin/v1/roles/{id}/permissions",
			"POST /admin/v1/roles/{id}/sync",
			"GET /admin/v1/menus",
			"POST /admin/v1/menus",
			"PUT /admin/v1/menus/{id}",
			"DELETE /admin/v1/menus/{id}",
			"GET /admin/v1/health");

	@Test
	void openApiListsExactlyThePrdEndpoints() {
		Reply reply = Api.service().get("/v3/api-docs", null);

		assertThat(reply.status()).as("GET /v3/api-docs").isEqualTo(200);
		assertThat(endpointsIn(reply.json().path("paths"))).as("endpoints in /v3/api-docs")
				.containsExactlyInAnyOrderElementsOf(PRD_ENDPOINTS);
	}

	/** "METHOD /path" for every operation under "paths", e.g. {"/admin/v1/roles": {"get": …, "post": …}}. */
	private List<String> endpointsIn(JsonNode paths) {
		List<String> endpoints = new ArrayList<>();
		for (Map.Entry<String, JsonNode> path : paths.properties()) {
			for (Map.Entry<String, JsonNode> method : path.getValue().properties()) {
				endpoints.add(method.getKey().toUpperCase() + " " + path.getKey());
			}
		}
		return endpoints;
	}
}
