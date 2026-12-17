package org.openphc.cce.admin.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openphc.cce.admin.audit.AuditAction;
import org.openphc.cce.admin.audit.AuditAssert;
import org.openphc.cce.admin.bootstrap.MenuSeedRunner;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.security.TestTokens;
import org.openphc.cce.admin.support.KeycloakMenus;
import org.openphc.cce.admin.support.KeycloakTestContainer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * /admin/v1/menus called the way a client calls it: a signed token, an ACTIVE local user, menus in a real
 * Keycloak. Keycloak can't roll back, and audit rows are written in a transaction of their own, so each test
 * starts by emptying the tables it reads and putting the 12 default menus back.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class MenuControllerTest {

	@Container
	@ServiceConnection
	static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

	static TestTokens tokens = new TestTokens();

	@DynamicPropertySource
	static void settings(DynamicPropertyRegistry registry) {
		registry.add("JWT_ISSUER", () -> TestTokens.ISSUER);
		registry.add("JWT_AUDIENCE", () -> TestTokens.AUDIENCE);
		registry.add("KEYCLOAK_BASE_URL", KeycloakTestContainer::baseUrl);
		registry.add("KEYCLOAK_CLIENT_SECRET", () -> KeycloakTestContainer.CLIENT_SECRET);
		registry.add("GATEWAY_BASE_URL", () -> "http://127.0.0.1:2");
		registry.add("JWT_JWK_SET_URI", tokens::jwkSetUri);
	}

	@AfterAll
	static void stopJwksServer() {
		tokens.stop();
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbc;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private KeycloakClient keycloakClient;

	@BeforeEach
	void startClean() {
		jdbc.update("DELETE FROM audit_log");
		jdbc.update("DELETE FROM role_menus");
		jdbc.update("DELETE FROM user_roles");
		jdbc.update("DELETE FROM users");
		// SUPER_ADMIN comes from the seed and stays
		jdbc.update("DELETE FROM roles WHERE is_system = false");
		jdbc.update("INSERT INTO users (keycloak_id, username, email, status) VALUES (?, ?, ?, ?)",
				"kc-admin", "admin", "admin@x.com", "ACTIVE");
		KeycloakMenus.resetToDefaults(keycloakClient);
	}

	// ---- GET /menus ----

	@Test
	void listIsTheSeedTree() throws Exception {
		getMenus()
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[*].key").value(contains("dashboard", "compliance", "facilities",
						"practitioners", "deviations", "patients", "intelligence", "events", "ingestion", "exports")))
				.andExpect(jsonPath("$.data[?(@.key == 'compliance')].children[*].key")
						.value(contains("protocol-detail")))
				.andExpect(jsonPath("$.data[?(@.key == 'patients')].children[*].key")
						.value(contains("patient-detail")))
				// Only those two have children, so every other NAV has an empty list
				.andExpect(jsonPath("$.data[*].children[*].key")
						.value(containsInAnyOrder("protocol-detail", "patient-detail")))
				.andExpect(jsonPath("$.pagination").doesNotExist());
	}

	@Test
	void inactiveMenusAreListed() throws Exception {
		KeycloakMenus.setAttribute(keycloakClient, "events", "isActive", "false");

		getMenus()
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[7].key").value("events"))
				.andExpect(jsonPath("$.data[7].isActive").value(false))
				.andExpect(jsonPath("$.data[6].isActive").value(true));
	}

	@Test
	void sameSortOrderIsOrderedByKey() throws Exception {
		// Inserted in reverse, so only the key can put them in order
		insertNav("tie-e", 15);
		insertNav("tie-d", 15);
		insertNav("tie-c", 15);
		insertNav("tie-b", 15);
		insertNav("tie-a", 15);

		getMenus()
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[0:7].key").value(contains("dashboard", "tie-a", "tie-b", "tie-c",
						"tie-d", "tie-e", "compliance")));
	}

	@Test
	void nodeHasEveryField() throws Exception {
		UUID patientsId = menuId("patients");
		UUID patientDetailId = menuId("patient-detail");

		// Patients is the 6th NAV; its only child is the patient detail page
		getMenus()
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data[5].key").value("patients"))
				.andExpect(jsonPath("$.data[5].children[0].id").value(patientDetailId.toString()))
				.andExpect(jsonPath("$.data[5].children[0].key").value("patient-detail"))
				.andExpect(jsonPath("$.data[5].children[0].label").value("Patient detail"))
				.andExpect(jsonPath("$.data[5].children[0].path").value("/compliance/patients/:id"))
				.andExpect(jsonPath("$.data[5].children[0].icon").value(nullValue()))
				.andExpect(jsonPath("$.data[5].children[0].type").value("DETAIL"))
				.andExpect(jsonPath("$.data[5].children[0].parentId").value(patientsId.toString()))
				.andExpect(jsonPath("$.data[5].children[0].sortOrder").value(61))
				.andExpect(jsonPath("$.data[5].children[0].isActive").value(true))
				.andExpect(jsonPath("$.data[5].children[0].children").value(empty()));
	}

	// ---- POST /menus: accepted ----

	@Test
	void createNavIs201WithOneAuditRow() throws Exception {
		String body = postMenu(nav("reports"))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.key").value("reports"))
				.andExpect(jsonPath("$.data.label").value("Reports"))
				.andExpect(jsonPath("$.data.path").value("/reports"))
				.andExpect(jsonPath("$.data.icon").value("DocumentIcon"))
				.andExpect(jsonPath("$.data.type").value("NAV"))
				.andExpect(jsonPath("$.data.parentId").value(nullValue()))
				.andExpect(jsonPath("$.data.sortOrder").value(110))
				.andExpect(jsonPath("$.data.isActive").value(true))
				.andExpect(jsonPath("$.data.children").value(empty()))
				.andReturn().getResponse().getContentAsString();
		String id = objectMapper.readTree(body).path("data").path("id").asText();

		KeycloakRole saved = KeycloakMenus.find(keycloakClient, "reports");
		assertThat(saved.id()).isEqualTo(id);
		assertThat(saved.attributes()).isEqualTo(Map.of("label", "Reports", "path", "/reports", "icon",
				"DocumentIcon", "type", "NAV", "sortOrder", "110", "isActive", "true"));
		AuditAssert.exactlyOneRow(jdbc, AuditAction.MENU_CREATED, id);
		Map<String, Object> audit = jdbc.queryForMap("SELECT entity_type, actor_username, before,"
				+ " after ->> 'key' AS after_key, after ->> 'sortOrder' AS after_sort FROM audit_log WHERE entity_id = ?", id);
		assertThat(audit.get("entity_type")).isEqualTo("MENU");
		assertThat(audit.get("actor_username")).isEqualTo("admin");
		assertThat(audit.get("before")).isNull();
		assertThat(audit.get("after_key")).isEqualTo("reports");
		assertThat(audit.get("after_sort")).isEqualTo("110");
	}

	@Test
	void createDetailUnderANav() throws Exception {
		UUID complianceId = menuId("compliance");

		postMenu(detail("site-detail", complianceId))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.type").value("DETAIL"))
				.andExpect(jsonPath("$.data.parentId").value(complianceId.toString()));

		// It shows up under its parent in the tree
		getMenus()
				.andExpect(jsonPath("$.data[?(@.key == 'compliance')].children[*].key")
						.value(contains("protocol-detail", "site-detail")));
	}

	@Test
	void missingIsActiveMeansActive() throws Exception {
		Map<String, Object> body = nav("reports");
		body.remove("isActive");

		postMenu(body)
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.isActive").value(true));
	}

	@Test
	void inactiveCanBeCreated() throws Exception {
		Map<String, Object> body = nav("reports");
		body.put("isActive", false);

		postMenu(body)
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.isActive").value(false));
	}

	@Test
	void blankIconIsStoredAsNoIcon() throws Exception {
		Map<String, Object> body = nav("reports");
		body.put("icon", "   ");

		postMenu(body)
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.data.icon").value(nullValue()));
		assertThat(KeycloakMenus.find(keycloakClient, "reports").attributes()).doesNotContainKey("icon");
	}

	// ---- POST /menus: rejected by the shape checks ----

	@Test
	void missingLabelIs400() throws Exception {
		Map<String, Object> body = nav("reports");
		body.remove("label");
		expectRejected(body, "Invalid request: label must not be blank.");
	}

	@Test
	void missingPathIs400() throws Exception {
		Map<String, Object> body = nav("reports");
		body.remove("path");
		expectRejected(body, "Invalid request: path must not be blank.");
	}

	@Test
	void missingTypeIs400() throws Exception {
		Map<String, Object> body = nav("reports");
		body.remove("type");
		expectRejected(body, "Invalid request: type must not be null.");
	}

	@Test
	void unknownTypeIs400() throws Exception {
		Map<String, Object> body = nav("reports");
		body.put("type", "MENU");
		expectRejected(body, "Invalid request: type must be NAV or DETAIL.");
	}

	@Test
	void missingSortOrderIs400() throws Exception {
		Map<String, Object> body = nav("reports");
		body.remove("sortOrder");
		expectRejected(body, "Invalid request: sortOrder must not be null.");
	}

	@Test
	void badKeyFormatIs400() throws Exception {
		expectRejected(nav("Patient_Detail"), "Invalid request: key must be lowercase letters, digits and hyphens,"
				+ " starting with a letter (e.g. patient-detail).");
	}

	@Test
	void blankLabelIs400() throws Exception {
		Map<String, Object> body = nav("reports");
		body.put("label", "   ");
		expectRejected(body, "Invalid request: label must not be blank.");
	}

	@Test
	void tooLongLabelIs400() throws Exception {
		Map<String, Object> body = nav("reports");
		body.put("label", "x".repeat(256));
		expectRejected(body, "Invalid request: label size must be between 0 and 255.");
	}

	@Test
	void everyBadFieldIsNamedAtOnce() throws Exception {
		Map<String, Object> body = nav("reports");
		body.remove("label");
		body.remove("path");
		expectRejected(body, "Invalid request: label must not be blank; path must not be blank.");
	}

	// ---- POST /menus: duplicate key ----

	@Test
	void existingKeyIs409() throws Exception {
		postMenu(nav("dashboard"))
				.andExpect(status().isConflict())
				.andExpect(content().json("{\"error\":{\"code\":\"DUPLICATE_MENU_KEY\","
						+ "\"message\":\"A menu with key 'dashboard' already exists.\"}}", JsonCompareMode.STRICT));

		Integer auditRows = jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class);
		assertThat(KeycloakMenus.count(keycloakClient)).isEqualTo(12);
		assertThat(auditRows).isZero();
	}

	// ---- POST /menus: rejected by the parent rules ----

	@Test
	void detailWithoutParentIs400() throws Exception {
		expectRejected(detail("site-detail", null), "A DETAIL menu needs a NAV parent in parentId.");
	}

	@Test
	void navWithParentIs400() throws Exception {
		Map<String, Object> body = nav("reports");
		body.put("parentId", menuId("compliance").toString());
		expectRejected(body, "A NAV menu has no parent; leave parentId empty.");
	}

	@Test
	void unknownParentIs400() throws Exception {
		UUID unknown = UUID.fromString("00000000-0000-0000-0000-000000000001");
		expectRejected(detail("site-detail", unknown),
				"parentId 00000000-0000-0000-0000-000000000001 is not a menu.");
	}

	@Test
	void detailUnderDetailIs400() throws Exception {
		expectRejected(detail("site-detail", menuId("patient-detail")),
				"The parent of a DETAIL menu must be a NAV menu; 'patient-detail' is a DETAIL.");
	}

	// ---- PUT /menus/{id}: accepted ----

	@Test
	void changingTheLabelIs200WithBeforeAndAfter() throws Exception {
		UUID eventsId = menuId("events");
		Map<String, Object> body = currentBody("events");
		body.put("label", "Event stream");

		putMenu(eventsId, body)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.id").value(eventsId.toString()))
				.andExpect(jsonPath("$.data.key").value("events"))
				.andExpect(jsonPath("$.data.label").value("Event stream"))
				.andExpect(jsonPath("$.data.sortOrder").value(80));

		AuditAssert.exactlyOneRow(jdbc, AuditAction.MENU_UPDATED, eventsId.toString());
		Map<String, Object> audit = jdbc.queryForMap("SELECT entity_type, before ->> 'label' AS before_label,"
				+ " after ->> 'label' AS after_label, after ->> 'path' AS after_path FROM audit_log WHERE entity_id = ?",
				eventsId.toString());
		assertThat(audit.get("entity_type")).isEqualTo("MENU");
		assertThat(audit.get("before_label")).isEqualTo("Events");
		assertThat(audit.get("after_label")).isEqualTo("Event stream");
		assertThat(audit.get("after_path")).as("unchanged fields are in after too").isEqualTo("/events");
		assertThat(KeycloakMenus.find(keycloakClient, "events").attributes()).containsEntry("label", "Event stream");
	}

	@Test
	void eachEditableFieldWritesOneAuditRow() throws Exception {
		UUID eventsId = menuId("events");
		Map<String, Object> changes = new LinkedHashMap<>();
		changes.put("label", "Event stream");
		changes.put("path", "/event-stream");
		changes.put("icon", "BellIcon");
		changes.put("sortOrder", 85);
		changes.put("isActive", false);

		int expectedRows = 0;
		for (Map.Entry<String, Object> change : changes.entrySet()) {
			Map<String, Object> body = currentBody("events");
			body.put(change.getKey(), change.getValue());

			putMenu(eventsId, body)
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.data." + change.getKey()).value(change.getValue()));

			expectedRows++;
			Integer rows = jdbc.queryForObject("SELECT count(*) FROM audit_log WHERE action = 'MENU_UPDATED'",
					Integer.class);
			assertThat(rows).as("after changing %s", change.getKey()).isEqualTo(expectedRows);
		}
	}

	@Test
	void sameValuesWriteNothing() throws Exception {
		UUID eventsId = menuId("events");
		KeycloakRole before = KeycloakMenus.find(keycloakClient, "events");

		putMenu(eventsId, currentBody("events"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.label").value("Events"));

		Integer auditRows = jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class);
		assertThat(auditRows).isZero();
		assertThat(KeycloakMenus.find(keycloakClient, "events")).isEqualTo(before);
	}

	@Test
	void detailCanMoveToAnotherNav() throws Exception {
		UUID patientDetailId = menuId("patient-detail");
		UUID complianceId = menuId("compliance");
		Map<String, Object> body = currentBody("patient-detail");
		body.put("parentId", complianceId.toString());

		putMenu(patientDetailId, body)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.parentId").value(complianceId.toString()));
	}

	@Test
	void childlessDetailCanBecomeANav() throws Exception {
		UUID patientDetailId = menuId("patient-detail");
		Map<String, Object> body = currentBody("patient-detail");
		body.put("type", "NAV");
		body.remove("parentId");

		putMenu(patientDetailId, body)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.data.type").value("NAV"))
				.andExpect(jsonPath("$.data.parentId").value(nullValue()));
	}

	// ---- PUT /menus/{id}: rejected ----

	@Test
	void unknownIdIs404() throws Exception {
		UUID unknown = UUID.fromString("00000000-0000-0000-0000-000000000001");
		putMenu(unknown, currentBody("events"))
				.andExpect(status().isNotFound())
				.andExpect(content().json(errorJson("MENU_NOT_FOUND",
						"No menu with id 00000000-0000-0000-0000-000000000001."), JsonCompareMode.STRICT));
	}

	@Test
	void differentKeyIs400() throws Exception {
		Map<String, Object> body = currentBody("events");
		body.put("key", "event-stream");
		expectPutRejected("events", body, "Menu key cannot be changed (consoles find their screens by it)."
				+ " To use a different key, create a new menu. Nothing was changed.");
	}

	@Test
	void missingIsActiveIs400() throws Exception {
		Map<String, Object> body = currentBody("events");
		body.remove("isActive");
		expectPutRejected("events", body, "Invalid request: isActive must not be null.");
	}

	@Test
	void shapeChecksRunOnPutToo() throws Exception {
		Map<String, Object> body = currentBody("events");
		body.put("label", "   ");
		expectPutRejected("events", body, "Invalid request: label must not be blank.");
	}

	@Test
	void ownIdAsParentIs400() throws Exception {
		// events is a NAV, so without the self check it would pass as "a NAV parent"
		Map<String, Object> body = currentBody("events");
		body.put("type", "DETAIL");
		body.put("parentId", menuId("events").toString());
		expectPutRejected("events", body, "A menu cannot be its own parent.");
	}

	@Test
	void navWithParentIs400OnPut() throws Exception {
		Map<String, Object> body = currentBody("events");
		body.put("parentId", menuId("compliance").toString());
		expectPutRejected("events", body, "A NAV menu has no parent; leave parentId empty.");
	}

	@Test
	void detailWithoutParentIs400OnPut() throws Exception {
		Map<String, Object> body = currentBody("patient-detail");
		body.remove("parentId");
		expectPutRejected("patient-detail", body, "A DETAIL menu needs a NAV parent in parentId.");
	}

	@Test
	void unknownParentIs400OnPut() throws Exception {
		Map<String, Object> body = currentBody("patient-detail");
		body.put("parentId", "00000000-0000-0000-0000-000000000001");
		expectPutRejected("patient-detail", body, "parentId 00000000-0000-0000-0000-000000000001 is not a menu.");
	}

	@Test
	void detailUnderDetailIs400OnPut() throws Exception {
		Map<String, Object> body = currentBody("patient-detail");
		body.put("parentId", menuId("protocol-detail").toString());
		expectPutRejected("patient-detail", body,
				"The parent of a DETAIL menu must be a NAV menu; 'protocol-detail' is a DETAIL.");
	}

	@Test
	void navWithChildrenCannotBecomeDetail() throws Exception {
		Map<String, Object> body = currentBody("compliance");
		body.put("type", "DETAIL");
		body.put("parentId", menuId("dashboard").toString());
		expectPutRejected("compliance", body, "'compliance' has DETAIL menus under it, so it can't become a DETAIL."
				+ " Move or delete them first. Nothing was changed.");
	}

	@Test
	void idThatIsNotAUuidIs400() throws Exception {
		mockMvc.perform(put("/admin/v1/menus/abc")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(currentBody("events"))))
				.andExpect(status().isBadRequest())
				.andExpect(content().json(errorJson("VALIDATION_ERROR", "Invalid request: id has an invalid value."),
						JsonCompareMode.STRICT));
	}

	// ---- DELETE /menus/{id} ----

	@Test
	void deletingADetailIs204WithItsLinksGone() throws Exception {
		UUID patientDetailId = menuId("patient-detail");
		UUID dashboardId = menuId("dashboard");
		String roleAName = uniqueRoleName();
		String roleBName = uniqueRoleName();
		UUID roleA = insertRole(roleAName);
		UUID roleB = insertRole(roleBName);
		linkRoleToMenu(roleAName, patientDetailId);
		linkRoleToMenu(roleBName, patientDetailId);
		linkRoleToMenu(roleAName, dashboardId);

		deleteMenu(patientDetailId)
				.andExpect(status().isNoContent())
				.andExpect(content().string(""));

		assertThat(keycloakClient.findClientRoleById(patientDetailId.toString())).isEmpty();
		assertThat(menusOfRole(roleBName)).isEmpty();
		assertThat(menusOfRole(roleAName)).as("other menus' links are untouched")
				.containsExactly(dashboardId.toString());

		AuditAssert.exactlyOneRow(jdbc, AuditAction.MENU_DELETED, patientDetailId.toString());
		Map<String, Object> audit = jdbc.queryForMap("SELECT entity_type, before -> 'menu' ->> 'key' AS menu_key,"
				+ " before -> 'roleIds' AS role_ids, after FROM audit_log WHERE entity_id = ?", patientDetailId.toString());
		// Sorted as text, like Postgres; Java's UUID order is signed and puts 8-f before 0-7
		List<String> expectedRoleIds = new ArrayList<>(List.of(roleA.toString(), roleB.toString()));
		Collections.sort(expectedRoleIds);
		assertThat(audit.get("entity_type")).isEqualTo("MENU");
		assertThat(audit.get("menu_key")).isEqualTo("patient-detail");
		assertThat(objectMapper.readTree(audit.get("role_ids").toString()))
				.isEqualTo(objectMapper.valueToTree(expectedRoleIds));
		assertThat(audit.get("after")).isNull();
	}

	@Test
	void deletingAChildlessNavIs204() throws Exception {
		UUID eventsId = menuId("events");

		deleteMenu(eventsId).andExpect(status().isNoContent());

		assertThat(KeycloakMenus.count(keycloakClient)).isEqualTo(11);
		String roleIds = jdbc.queryForObject("SELECT before ->> 'roleIds' FROM audit_log WHERE entity_id = ?",
				String.class, eventsId.toString());
		assertThat(roleIds).isEqualTo("[]");
	}

	@Test
	void deletingANavWithChildrenIs400() throws Exception {
		deleteMenu(menuId("compliance"))
				.andExpect(status().isBadRequest())
				.andExpect(content().json(errorJson("VALIDATION_ERROR", "'compliance' still has DETAIL menus under it."
						+ " Delete or move its DETAIL menus first. Nothing was deleted."), JsonCompareMode.STRICT));

		assertThat(KeycloakMenus.count(keycloakClient)).isEqualTo(12);
		assertThat(count("SELECT count(*) FROM audit_log")).isZero();
	}

	@Test
	void deletingAnUnknownIdIs404() throws Exception {
		deleteMenu(UUID.fromString("00000000-0000-0000-0000-000000000001"))
				.andExpect(status().isNotFound())
				.andExpect(content().json(errorJson("MENU_NOT_FOUND",
						"No menu with id 00000000-0000-0000-0000-000000000001."), JsonCompareMode.STRICT));
	}

	@Test
	void navCanBeDeletedOnceItsChildrenAreGone() throws Exception {
		deleteMenu(menuId("patient-detail")).andExpect(status().isNoContent());
		deleteMenu(menuId("patients")).andExpect(status().isNoContent());

		assertThat(KeycloakMenus.count(keycloakClient)).isEqualTo(10);
		assertThat(count("SELECT count(*) FROM audit_log WHERE action = 'MENU_DELETED'")).isEqualTo(2);
	}

	// ---- helpers ----

	private ResultActions getMenus() throws Exception {
		return mockMvc.perform(get("/admin/v1/menus").header("Authorization", "Bearer " + tokens.forUser("kc-admin")));
	}

	private ResultActions postMenu(Map<String, Object> body) throws Exception {
		return mockMvc.perform(post("/admin/v1/menus")
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(body)));
	}

	private ResultActions deleteMenu(UUID id) throws Exception {
		return mockMvc.perform(delete("/admin/v1/menus/" + id)
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin")));
	}

	/** A role in our table and its realm role in Keycloak, with the same name, as gateway sync leaves them. */
	private UUID insertRole(String name) {
		keycloakClient.createRealmRole(name, Map.of());
		return jdbc.queryForObject("INSERT INTO roles (name, display_name, is_system) VALUES (?, ?, false) RETURNING id",
				UUID.class, name, name);
	}

	/** Keycloak keeps realm roles between tests, so each test's roles get names of their own. */
	private String uniqueRoleName() {
		return "ROLE_" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
	}

	private void linkRoleToMenu(String roleName, UUID menuId) {
		String realmRoleId = keycloakClient.findRealmRoleByName(roleName).orElseThrow().id();
		keycloakClient.addComposites(realmRoleId, List.of(menuId.toString()));
	}

	private List<String> menusOfRole(String roleName) {
		String realmRoleId = keycloakClient.findRealmRoleByName(roleName).orElseThrow().id();
		return keycloakClient.listCompositeClientRoleIds(realmRoleId);
	}

	private int count(String sql) {
		return jdbc.queryForObject(sql, Integer.class);
	}

	private ResultActions putMenu(UUID id, Map<String, Object> body) throws Exception {
		return mockMvc.perform(put("/admin/v1/menus/" + id)
				.header("Authorization", "Bearer " + tokens.forUser("kc-admin"))
				.contentType(MediaType.APPLICATION_JSON)
				.content(objectMapper.writeValueAsString(body)));
	}

	/** 400 VALIDATION_ERROR with exactly this message; the menu is unchanged and no audit row is written. */
	private void expectPutRejected(String key, Map<String, Object> body, String message) throws Exception {
		UUID id = menuId(key);
		KeycloakRole before = KeycloakMenus.find(keycloakClient, key);

		putMenu(id, body)
				.andExpect(status().isBadRequest())
				.andExpect(content().json(errorJson("VALIDATION_ERROR", message), JsonCompareMode.STRICT));

		Integer auditRows = jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class);
		assertThat(KeycloakMenus.find(keycloakClient, key)).isEqualTo(before);
		assertThat(auditRows).isZero();
	}

	/** The menu as it is now, as a complete PUT body; tests change fields from it. */
	private Map<String, Object> currentBody(String key) {
		Map<String, String> attributes = KeycloakMenus.find(keycloakClient, key).attributes();
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("key", key);
		body.put("label", attributes.get("label"));
		body.put("path", attributes.get("path"));
		body.put("icon", attributes.get("icon"));
		body.put("type", attributes.get("type"));
		if (attributes.get("parentKey") != null) {
			body.put("parentId", menuId(attributes.get("parentKey")).toString());
		}
		body.put("sortOrder", Integer.parseInt(attributes.get("sortOrder")));
		body.put("isActive", Boolean.parseBoolean(attributes.get("isActive")));
		return body;
	}

	private String errorJson(String code, String message) throws Exception {
		return objectMapper.writeValueAsString(Map.of("error", Map.of("code", code, "message", message)));
	}

	/** 400 VALIDATION_ERROR with exactly this message, and nothing saved. */
	private void expectRejected(Map<String, Object> body, String message) throws Exception {
		String expected = objectMapper.writeValueAsString(
				Map.of("error", Map.of("code", "VALIDATION_ERROR", "message", message)));
		postMenu(body)
				.andExpect(status().isBadRequest())
				.andExpect(content().json(expected, JsonCompareMode.STRICT));

		Integer auditRows = jdbc.queryForObject("SELECT count(*) FROM audit_log", Integer.class);
		assertThat(KeycloakMenus.count(keycloakClient)).as("the 12 default menus only").isEqualTo(12);
		assertThat(auditRows).isZero();
	}

	/** A valid NAV body; tests change or remove fields from it. */
	private Map<String, Object> nav(String key) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("key", key);
		body.put("label", "Reports");
		body.put("path", "/" + key);
		body.put("icon", "DocumentIcon");
		body.put("type", "NAV");
		body.put("sortOrder", 110);
		body.put("isActive", true);
		return body;
	}

	/** A valid DETAIL body under the given parent (null leaves parentId out). */
	private Map<String, Object> detail(String key, UUID parentId) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("key", key);
		body.put("label", "Site detail");
		body.put("path", "/" + key + "/:id");
		body.put("type", "DETAIL");
		if (parentId != null) {
			body.put("parentId", parentId.toString());
		}
		body.put("sortOrder", 22);
		return body;
	}

	private UUID menuId(String key) {
		return UUID.fromString(KeycloakMenus.find(keycloakClient, key).id());
	}

	private void insertNav(String key, int sortOrder) {
		keycloakClient.createClientRole(MenuSeedRunner.MENU_PREFIX + key, Map.of("label", key, "path", "/" + key,
				"type", "NAV", "sortOrder", String.valueOf(sortOrder), "isActive", "true"));
	}
}
