package org.openphc.cce.admin.dto;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

/**
 * The body of PUT /roles/{id}/permissions on its own: read from JSON, cleaned in the constructor, then the
 * field checks. No app start.
 */
class RolePermissionsRequestTest {

	// Spring Boot's own JSON reader skips unknown fields; this one is set up the same way
	private static final ObjectMapper JSON = new ObjectMapper()
			.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

	private static ValidatorFactory factory;
	private static Validator validator;

	@BeforeAll
	static void startValidator() {
		factory = Validation.buildDefaultValidatorFactory();
		validator = factory.getValidator();
	}

	@AfterAll
	static void closeValidator() {
		factory.close();
	}

	// ---- cleaning ----

	@Test
	void methodIsTrimmedAndUppercased() throws Exception {
		RolePermissionsRequest request = read("{\"permissions\": ["
				+ "{\"httpMethod\": \" get \", \"uriPattern\": \"/a\"},"
				+ "{\"httpMethod\": \"Post\", \"uriPattern\": \"/b\"}]}");

		assertThat(request.permissions().get(0).httpMethod()).isEqualTo("GET");
		assertThat(request.permissions().get(1).httpMethod()).isEqualTo("POST");
		assertThat(failedFields(request)).isEmpty();
	}

	@Test
	void patternEndsAreTrimmed() throws Exception {
		RolePermissionsRequest request = read(oneRow("GET", "  /admin/v1/users "));

		assertThat(request.permissions().get(0).uriPattern()).isEqualTo("/admin/v1/users");
		assertThat(failedFields(request)).isEmpty();
	}

	@Test
	void blankNotesBecomeNone() throws Exception {
		RolePermissionsRequest request = read("{\"permissions\": [{\"httpMethod\": \"GET\", \"uriPattern\": \"/a\","
				+ " \"description\": \"  \", \"resourceCategory\": \"\"}]}");

		assertThat(request.permissions().get(0).description()).isNull();
		assertThat(request.permissions().get(0).resourceCategory()).isNull();
	}

	@Test
	void notesKeepTheirText() throws Exception {
		RolePermissionsRequest request = read("{\"permissions\": [{\"httpMethod\": \"GET\", \"uriPattern\": \"/a\","
				+ " \"description\": \" See users \", \"resourceCategory\": \" Users \"}]}");

		assertThat(request.permissions().get(0).description()).isEqualTo(" See users ");
		assertThat(request.permissions().get(0).resourceCategory()).isEqualTo(" Users ");
	}

	@Test
	void permissionNameInARowIsIgnored() throws Exception {
		RolePermissionsRequest request = read("{\"permissions\": [{\"permissionName\": \"OTHER\","
				+ " \"httpMethod\": \"GET\", \"uriPattern\": \"/a\"}]}");

		assertThat(failedFields(request)).isEmpty();
		assertThat(request.permissions().get(0).toString()).doesNotContain("OTHER");
	}

	// ---- checks ----

	@Test
	void unknownMethodIsRefused() throws Exception {
		assertThat(failedFields(read(oneRow("FOO", "/a"))))
				.containsExactly("permissions[0].httpMethod must be one of GET, POST, PUT, PATCH, DELETE");
		assertThat(failedFields(read(oneRow("OPTIONS", "/a"))))
				.containsExactly("permissions[0].httpMethod must be one of GET, POST, PUT, PATCH, DELETE");
	}

	@Test
	void patternWithoutLeadingSlashIsRefused() throws Exception {
		assertThat(failedFields(read(oneRow("GET", "admin/x"))))
				.containsExactly("permissions[0].uriPattern must start with /");
	}

	@Test
	void blankMethodOrPatternIsRefused() throws Exception {
		assertThat(failedFields(read(oneRow("  ", "  ")))).contains("permissions[0].httpMethod must not be blank",
				"permissions[0].uriPattern must not be blank");
		assertThat(failedFields(read("{\"permissions\": [{}]}"))).containsExactlyInAnyOrder(
				"permissions[0].httpMethod must not be blank", "permissions[0].uriPattern must not be blank");
	}

	@Test
	void tooLongIsRefused() throws Exception {
		String pattern513 = "/" + "a".repeat(512);
		String category256 = "c".repeat(256);

		assertThat(failedFields(read(row("GET", pattern513, null, category256)))).containsExactlyInAnyOrder(
				"permissions[0].uriPattern size must be between 0 and 512",
				"permissions[0].resourceCategory size must be between 0 and 255");
	}

	@Test
	void longestAllowedValuesPass() throws Exception {
		String pattern512 = "/" + "a".repeat(511);
		String category255 = "c".repeat(255);

		assertThat(failedFields(read(row("GET", pattern512, null, category255)))).isEmpty();
	}

	@Test
	void longDescriptionIsAccepted() throws Exception {
		assertThat(failedFields(read(row("GET", "/a", "d".repeat(10_000), null)))).isEmpty();
	}

	@Test
	void missingListIsRefused() throws Exception {
		assertThat(failedFields(read("{}"))).containsExactly("permissions must not be null");
		assertThat(failedFields(read("{\"permissions\": null}"))).containsExactly("permissions must not be null");
	}

	@Test
	void nullRowIsRefused() throws Exception {
		RolePermissionsRequest request = read("{\"permissions\": [{\"httpMethod\": \"GET\", \"uriPattern\": \"/a\"},"
				+ " null]}");

		// The validator's own path; the 400 message shows it as "permissions[1]"
		assertThat(failedFields(request)).containsExactly("permissions[1].<list element> must not be null");
	}

	@Test
	void emptyListPassesTheForm() throws Exception {
		// Refused later by the service, with its own message
		assertThat(failedFields(read("{\"permissions\": []}"))).isEmpty();
	}

	// ---- helpers ----

	private RolePermissionsRequest read(String body) throws Exception {
		return JSON.readValue(body, RolePermissionsRequest.class);
	}

	private String oneRow(String method, String pattern) throws Exception {
		return row(method, pattern, null, null);
	}

	private String row(String method, String pattern, String description, String category) throws Exception {
		// Built by hand, not from the record, so the JSON carries the raw (uncleaned) values
		return "{\"permissions\": [{\"httpMethod\": " + JSON.writeValueAsString(method)
				+ ", \"uriPattern\": " + JSON.writeValueAsString(pattern)
				+ ", \"description\": " + JSON.writeValueAsString(description)
				+ ", \"resourceCategory\": " + JSON.writeValueAsString(category) + "}]}";
	}

	/** Each failed check as "field message", e.g. "permissions[0].httpMethod must not be blank". */
	private List<String> failedFields(RolePermissionsRequest request) {
		Set<ConstraintViolation<RolePermissionsRequest>> violations = validator.validate(request);
		List<String> fields = new ArrayList<>();
		for (ConstraintViolation<RolePermissionsRequest> violation : violations) {
			fields.add(violation.getPropertyPath() + " " + violation.getMessage());
		}
		return fields;
	}
}
