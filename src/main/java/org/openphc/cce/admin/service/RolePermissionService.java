package org.openphc.cce.admin.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.openphc.cce.admin.audit.AuditAction;
import org.openphc.cce.admin.audit.AuditWriter;
import org.openphc.cce.admin.client.GatewaySyncClient;
import org.openphc.cce.admin.client.GatewaySyncException;
import org.openphc.cce.admin.dto.PermissionRow;
import org.openphc.cce.admin.dto.PermissionSnapshot;
import org.openphc.cce.admin.dto.RoleResponse;
import org.openphc.cce.admin.dto.RolePermissionsRequest;
import org.openphc.cce.admin.dto.RolePermissionsSnapshot;
import org.openphc.cce.admin.entity.ApiPermission;
import org.openphc.cce.admin.error.ApiException;
import org.openphc.cce.admin.error.ErrorCode;
import org.openphc.cce.admin.repository.ApiPermissionRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.AntPathMatcher;

/** A role's API permissions: the gateway's rules for which method and path the role may call. */
@Service
public class RolePermissionService {

	private static final String ENTITY_TYPE = "ROLE";
	// The call every role must keep, or its users cannot load their sidebar
	private static final String SIDEBAR_METHOD = "GET";
	private static final String SIDEBAR_PATH = "/admin/v1/me/menus";
	// The same matcher the gateway uses, so a pattern is read here exactly as the gateway reads it
	private static final AntPathMatcher PATHS = new AntPathMatcher();

	private final RoleCatalog roleCatalog;
	private final RoleLock roleLock;
	private final ApiPermissionRepository apiPermissionRepository;
	private final AuditWriter auditWriter;
	private final GatewaySyncClient gatewaySyncClient;
	private final TransactionTemplate newTransaction;

	public RolePermissionService(RoleCatalog roleCatalog, RoleLock roleLock,
			ApiPermissionRepository apiPermissionRepository, AuditWriter auditWriter,
			GatewaySyncClient gatewaySyncClient, PlatformTransactionManager transactionManager) {
		this.roleCatalog = roleCatalog;
		this.roleLock = roleLock;
		this.apiPermissionRepository = apiPermissionRepository;
		this.auditWriter = auditWriter;
		this.gatewaySyncClient = gatewaySyncClient;
		// A transaction that this class starts and commits itself, so the gateway is called only after the commit
		this.newTransaction = new TransactionTemplate(transactionManager);
	}

	/** The role's rows, oldest first: the order they were saved in. */
	public List<PermissionSnapshot> get(UUID roleId) {
		Optional<RoleResponse> found = roleCatalog.findById(roleId);
		if (found.isEmpty()) {
			throw RoleService.notFound(roleId);
		}
		return rowsOf(found.get().name());
	}

	/**
	 * Replaces the role's rows with the given list. The checks, the new rows and the audit row run in one
	 * transaction, which commits before the gateway is asked to sync: the gateway reads the table over its own
	 * connection and would not see uncommitted rows. A failed sync leaves everything saved.
	 */
	public List<PermissionSnapshot> put(UUID roleId, RolePermissionsRequest request) {
		Saved saved = newTransaction.execute(status -> replaceRows(roleId, request.permissions()));
		if (saved.changed()) {
			// Committed: the gateway can now see the new rows
			syncAfterSave(roleId);
		}
		return saved.rows();
	}

	/**
	 * Asks the gateway to sync again, e.g. after a failed save. Nothing in this service changes, so there is no
	 * audit row; system roles can be synced too, as the gateway always syncs every role. Not in a transaction:
	 * no database connection is held while the gateway is called.
	 */
	public void sync(UUID roleId) {
		// An unknown id never starts a sync
		if (roleCatalog.findById(roleId).isEmpty()) {
			throw RoleService.notFound(roleId);
		}
		try {
			gatewaySyncClient.sync(roleId);
		} catch (GatewaySyncException e) {
			throw new ApiException(HttpStatus.BAD_GATEWAY, ErrorCode.KEYCLOAK_SYNC_FAILED,
					"Sync failed. " + e.getMessage() + " Retry with POST /admin/v1/roles/" + roleId + "/sync.");
		}
	}

	/** The checks, then the new rows and their audit row. Writes nothing when the list is the same as now. */
	private Saved replaceRows(UUID roleId, List<PermissionRow> sent) {
		// Locked: a second save of the same role (e.g. a double click) waits here until this one commits,
		// then sees the saved rows
		roleLock.lock(roleId);
		Optional<RoleResponse> found = roleCatalog.findById(roleId);
		if (found.isEmpty()) {
			throw RoleService.notFound(roleId);
		}
		RoleResponse role = found.get();
		// Before the list checks: nothing about a system role may change, so its list is not worth checking
		if (role.isSystem()) {
			throw RoleService.systemRole(role.name());
		}
		if (sent.isEmpty()) {
			throw invalid("A role needs at least one permission: GET /admin/v1/me/menus, so its users can load"
					+ " their sidebar. Nothing was changed.");
		}
		if (!keepsSidebar(sent)) {
			throw invalid("Every role must keep GET /admin/v1/me/menus, or its users cannot load their sidebar."
					+ " Add it back to the list and save again. Nothing was changed.");
		}

		List<PermissionRow> wanted = withoutRepeats(sent);
		// Only the rows named after this role; other permission sets in the table are never touched
		List<ApiPermission> current = apiPermissionRepository.findByPermissionNameOrderById(role.name());
		if (keysOfRows(wanted).equals(keysOfEntities(current))) {
			// Same list as now: nothing to save, nothing to audit and nothing to sync
			return new Saved(snapshotsOf(current), false);
		}

		RolePermissionsSnapshot before = auditSnapshot(snapshotsOf(current));
		apiPermissionRepository.deleteAll(current);
		for (PermissionRow row : wanted) {
			// The name always comes from the role in the URL, never from the body
			apiPermissionRepository.save(new ApiPermission(role.name(), row.httpMethod(), row.uriPattern(),
					row.description(), row.resourceCategory()));
		}
		// Write now rather than at commit, so a database error surfaces here
		apiPermissionRepository.flush();

		// Inserted in the order sent, so by id they come back in that order
		List<PermissionSnapshot> saved = rowsOf(role.name());
		auditWriter.record(AuditAction.ROLE_PERMISSIONS_UPDATED, ENTITY_TYPE, roleId.toString(), before,
				auditSnapshot(saved));
		return new Saved(saved, true);
	}

	/** True when one GET row lets the sidebar call through, read the same way the gateway reads it. */
	private boolean keepsSidebar(List<PermissionRow> rows) {
		for (PermissionRow row : rows) {
			if (row.httpMethod().equals(SIDEBAR_METHOD) && PATHS.match(row.uriPattern(), SIDEBAR_PATH)) {
				return true;
			}
		}
		return false;
	}

	/** The list with each (method, pattern) once; when one is sent twice, the first is kept. */
	private List<PermissionRow> withoutRepeats(List<PermissionRow> rows) {
		Set<String> seen = new HashSet<>();
		List<PermissionRow> kept = new ArrayList<>();
		for (PermissionRow row : rows) {
			// A space can't be part of a method, so it safely separates the two
			String door = row.httpMethod() + " " + row.uriPattern();
			if (!seen.contains(door)) {
				seen.add(door);
				kept.add(row);
			}
		}
		return kept;
	}

	private Set<PermissionKey> keysOfRows(List<PermissionRow> rows) {
		Set<PermissionKey> keys = new HashSet<>();
		for (PermissionRow row : rows) {
			keys.add(new PermissionKey(row.httpMethod(), row.uriPattern(), row.description(),
					row.resourceCategory()));
		}
		return keys;
	}

	private Set<PermissionKey> keysOfEntities(List<ApiPermission> rows) {
		Set<PermissionKey> keys = new HashSet<>();
		for (ApiPermission row : rows) {
			keys.add(new PermissionKey(row.getHttpMethod(), row.getUriPattern(), row.getDescription(),
					row.getResourceCategory()));
		}
		return keys;
	}

	/** Only the rows named after the role; other permission sets in the table are never read. */
	private List<PermissionSnapshot> rowsOf(String roleName) {
		return snapshotsOf(apiPermissionRepository.findByPermissionNameOrderById(roleName));
	}

	private List<PermissionSnapshot> snapshotsOf(List<ApiPermission> rows) {
		List<PermissionSnapshot> snapshots = new ArrayList<>();
		for (ApiPermission row : rows) {
			snapshots.add(PermissionSnapshot.of(row));
		}
		return snapshots;
	}

	/** Rows sorted by path, then method, so the before and after of one save line up row by row. */
	private RolePermissionsSnapshot auditSnapshot(List<PermissionSnapshot> rows) {
		List<PermissionSnapshot> sorted = new ArrayList<>(rows);
		sorted.sort(RolePermissionService::byPatternThenMethod);
		return new RolePermissionsSnapshot(sorted);
	}

	private static int byPatternThenMethod(PermissionSnapshot a, PermissionSnapshot b) {
		int byPattern = a.uriPattern().compareTo(b.uriPattern());
		if (byPattern != 0) {
			return byPattern;
		}
		return a.httpMethod().compareTo(b.httpMethod());
	}

	private void syncAfterSave(UUID roleId) {
		try {
			gatewaySyncClient.sync(roleId);
		} catch (GatewaySyncException e) {
			throw new ApiException(HttpStatus.BAD_GATEWAY, ErrorCode.KEYCLOAK_SYNC_FAILED,
					"Permissions saved. " + e.getMessage() + " Retry with POST /admin/v1/roles/" + roleId + "/sync.");
		}
	}

	private ApiException invalid(String message) {
		return new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, message);
	}

	/** What a save left behind, and whether anything was written (a same list writes nothing and is not synced). */
	private record Saved(List<PermissionSnapshot> rows, boolean changed) {
	}

	/** Everything a row holds besides its name and id: two lists are the same when these sets are equal. */
	private record PermissionKey(String httpMethod, String uriPattern, String description, String resourceCategory) {
	}
}
