package org.openphc.cce.admin.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.openphc.cce.admin.api.PageParams;
import org.openphc.cce.admin.audit.AuditAction;
import org.openphc.cce.admin.audit.AuditWriter;
import org.openphc.cce.admin.client.GatewaySyncClient;
import org.openphc.cce.admin.client.GatewaySyncException;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.client.KeycloakConflictException;
import org.openphc.cce.admin.client.KeycloakException;
import org.openphc.cce.admin.client.KeycloakRole;
import org.openphc.cce.admin.dto.CreateRoleRequest;
import org.openphc.cce.admin.dto.CreatedRole;
import org.openphc.cce.admin.dto.DeletedRole;
import org.openphc.cce.admin.dto.MenuSnapshot;
import org.openphc.cce.admin.dto.PermissionSnapshot;
import org.openphc.cce.admin.dto.RoleResponse;
import org.openphc.cce.admin.dto.RoleSnapshot;
import org.openphc.cce.admin.dto.UpdateRoleRequest;
import org.openphc.cce.admin.entity.ApiPermission;
import org.openphc.cce.admin.error.ApiException;
import org.openphc.cce.admin.error.ErrorCode;
import org.openphc.cce.admin.repository.ApiPermissionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Roles: list, read, create, change and delete. A role is a Keycloak realm role marked as this service's
 * (RoleCatalog); its permission rows stay in api_permissions, keyed by the role's name.
 */
@Service
public class RoleService {

	private static final Logger log = LoggerFactory.getLogger(RoleService.class);

	private static final String ENTITY_TYPE = "ROLE";
	// The row every role needs so its users can load their header (/me) and sidebar (/me/menus); it also
	// makes the gateway keep the role
	private static final String ME_METHOD = "GET";
	private static final String ME_PATH = "/admin/v1/me/**";

	private final KeycloakClient keycloakClient;
	private final RoleCatalog roleCatalog;
	private final MenuCatalog menuCatalog;
	private final ApiPermissionRepository apiPermissionRepository;
	private final AuditWriter auditWriter;
	private final GatewaySyncClient gatewaySyncClient;
	private final TransactionTemplate newTransaction;

	public RoleService(KeycloakClient keycloakClient, RoleCatalog roleCatalog, MenuCatalog menuCatalog,
			ApiPermissionRepository apiPermissionRepository, AuditWriter auditWriter,
			GatewaySyncClient gatewaySyncClient, PlatformTransactionManager transactionManager) {
		this.keycloakClient = keycloakClient;
		this.roleCatalog = roleCatalog;
		this.menuCatalog = menuCatalog;
		this.apiPermissionRepository = apiPermissionRepository;
		this.auditWriter = auditWriter;
		this.gatewaySyncClient = gatewaySyncClient;
		// A transaction that this class starts and commits itself, so the gateway is called only after the commit
		this.newTransaction = new TransactionTemplate(transactionManager);
	}

	/** One page of roles, A to Z by name. Only this service's roles; other realm roles never appear. */
	public Page<RoleResponse> list(PageParams params) {
		List<RoleResponse> all = roleCatalog.all();
		// Pages are counted from 0 in Spring and from 1 in our API
		PageRequest request = PageRequest.of(params.page() - 1, params.pageSize());
		int from = (int) Math.min(request.getOffset(), all.size());
		int to = Math.min(from + params.pageSize(), all.size());
		return new PageImpl<>(new ArrayList<>(all.subList(from, to)), request, all.size());
	}

	public RoleResponse get(UUID id) {
		return find(id);
	}

	/**
	 * Creates the realm role in Keycloak, then saves its /me permission row and the audit row in one transaction,
	 * and only after that commit asks the gateway to sync: the gateway reads the table over its own connection
	 * and would not see uncommitted rows. If the save fails, the new realm role is deleted again. A failed sync
	 * leaves everything saved.
	 */
	public RoleResponse create(CreateRoleRequest request) {
		String name = request.name();
		checkNameIsFree(name);

		// The database keeps microseconds elsewhere; the same precision here keeps every date alike
		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		String description = emptyToNull(request.description());
		KeycloakRole created;
		try {
			created = keycloakClient.createRealmRole(name,
					RoleCatalog.attributes(request.displayName(), description, false, now, now));
		} catch (KeycloakConflictException e) {
			// Another request created the same name between the checks above and this call
			throw duplicateName(name);
		} catch (KeycloakException e) {
			// When creates of the same name race, Keycloak's own database may refuse the loser before Keycloak can
			// answer 409; it then answers 500. If the role is there now, another request won.
			if (keycloakClient.findRealmRoleByName(name).isPresent()) {
				throw duplicateName(name);
			}
			throw e;
		}
		RoleResponse role = new RoleResponse(UUID.fromString(created.id()), name, request.displayName(), description,
				false, now, now);

		try {
			newTransaction.executeWithoutResult(status -> saveMeRow(role));
		} catch (RuntimeException e) {
			undoCreate(role);
			throw e;
		}
		// Committed: the gateway can now see the new row
		syncAfterCreate(role.id());
		return role;
	}

	/** Our own name, a gateway permission set's name or any other Keycloak realm role's name is taken. */
	private void checkNameIsFree(String name) {
		if (roleCatalog.findByName(name).isPresent()) {
			throw duplicateName(name);
		}
		if (apiPermissionRepository.existsByPermissionName(name)) {
			throw new ApiException(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_ROLE_NAME,
					"This name is already used by an existing permission set in the gateway. Choose another name.");
		}
		if (keycloakClient.findRealmRoleByName(name).isPresent()) {
			throw new ApiException(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_ROLE_NAME,
					"Keycloak already has a role named '" + name + "'. Choose another name.");
		}
	}

	private void saveMeRow(RoleResponse role) {
		ApiPermission meRow = new ApiPermission(role.name(), ME_METHOD, ME_PATH, null, null);
		apiPermissionRepository.saveAndFlush(meRow);

		List<PermissionSnapshot> permissions = new ArrayList<>();
		permissions.add(PermissionSnapshot.of(meRow));
		auditWriter.record(AuditAction.ROLE_CREATED, ENTITY_TYPE, role.id().toString(), null,
				new CreatedRole(RoleSnapshot.of(role), permissions));
	}

	/** One try to delete the realm role just created; if that fails too, the log line says what to delete. */
	private void undoCreate(RoleResponse role) {
		try {
			keycloakClient.deleteRealmRole(role.id().toString());
		} catch (KeycloakException e) {
			log.error("Role {} was created in Keycloak, saving its permission row failed, and deleting it again failed"
					+ " too: delete realm role {} ({}) in Keycloak by hand. Reason: {}", role.name(), role.name(),
					role.id(), e.getMessage());
		}
	}

	/**
	 * Changes a role's display name and description. They live only in Keycloak's attributes, so there is no
	 * gateway sync. The same values as now write nothing and no audit row.
	 */
	public RoleResponse update(UUID id, UpdateRoleRequest request) {
		RoleResponse role = find(id);
		// Before the name check: a rename of a system role is refused as "can't change", not as "rename"
		if (role.isSystem()) {
			throw systemRole(role.name());
		}
		if (request.name() != null && !request.name().equals(role.name())) {
			throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR,
					"Role name cannot be changed (it is used in Keycloak and the gateway). Only displayName and"
							+ " description can be edited. To use a different name, create a new role. Nothing was changed.");
		}

		String description = emptyToNull(request.description());
		boolean sameDisplayName = Objects.equals(request.displayName(), role.displayName());
		boolean sameDescription = Objects.equals(description, role.description());
		if (sameDisplayName && sameDescription) {
			// Same values as now: nothing to save and nothing to audit
			return role;
		}

		Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
		Instant createdAt = role.createdAt();
		if (createdAt == null) {
			createdAt = now;
		}
		keycloakClient.updateRealmRoleAttributes(id.toString(),
				RoleCatalog.attributes(request.displayName(), description, false, createdAt, now));
		RoleResponse changed = new RoleResponse(id, role.name(), request.displayName(), description, false,
				createdAt, now);
		auditWriter.recordAfterKeycloak(AuditAction.ROLE_UPDATED, ENTITY_TYPE, id.toString(), RoleSnapshot.of(role),
				RoleSnapshot.of(changed));
		return changed;
	}

	/**
	 * Deletes a role that no user holds: its permission rows, the audit row and, last before the commit, its
	 * realm role in Keycloak (its menus and user mappings go with it). A Keycloak failure rolls the database back.
	 * After the commit the gateway is synced; a failed sync leaves the delete in place.
	 */
	public void delete(UUID id) {
		RoleResponse role = find(id);
		if (role.isSystem()) {
			throw systemRole(role.name());
		}
		// Any Keycloak user counts, active or not: users get their roles back when they are activated again
		if (!keycloakClient.listUserIdsWithRealmRole(role.name()).isEmpty()) {
			throw roleInUse(role.name());
		}
		newTransaction.executeWithoutResult(status -> deleteRole(role));
		// Committed: the gateway now drops the role's rules
		syncAfterDelete(role.id(), role.name());
	}

	private void deleteRole(RoleResponse role) {
		// Only the rows named after this role; other permission sets in the table are never touched
		List<ApiPermission> rows = apiPermissionRepository.findByPermissionNameOrderById(role.name());
		List<PermissionSnapshot> permissions = new ArrayList<>();
		for (ApiPermission row : rows) {
			permissions.add(PermissionSnapshot.of(row));
		}
		DeletedRole before = new DeletedRole(RoleSnapshot.of(role), menuKeysOf(role.id()), permissions);

		apiPermissionRepository.deleteAll(rows);
		auditWriter.record(AuditAction.ROLE_DELETED, ENTITY_TYPE, role.id().toString(), before, null);
		// Write now rather than at commit, so a database error surfaces before Keycloak is touched
		apiPermissionRepository.flush();

		keycloakClient.deleteRealmRole(role.id().toString());
	}

	/** The keys of the menus inside the role's realm role, A to Z, for the audit row. */
	private List<String> menuKeysOf(UUID roleId) {
		Set<String> ids = new HashSet<>(keycloakClient.listCompositeClientRoleIds(roleId.toString()));
		List<String> keys = new ArrayList<>();
		for (MenuSnapshot menu : menuCatalog.all()) {
			if (ids.contains(menu.id().toString())) {
				keys.add(menu.key());
			}
		}
		Collections.sort(keys);
		return keys;
	}

	private RoleResponse find(UUID id) {
		Optional<RoleResponse> found = roleCatalog.findById(id);
		if (found.isEmpty()) {
			throw notFound(id);
		}
		return found.get();
	}

	private void syncAfterDelete(UUID roleId, String name) {
		try {
			gatewaySyncClient.sync(roleId);
		} catch (GatewaySyncException e) {
			// The role is gone, so it can't be synced on its own; the gateway's reason is in the warning log
			throw new ApiException(HttpStatus.BAD_GATEWAY, ErrorCode.KEYCLOAK_SYNC_FAILED,
					"Role deleted. Gateway sync failed: " + e.getMessage() + " The gateway keeps the rules of " + name
							+ " until the next successful sync of any role; no token carries the role any more.");
		}
	}

	private void syncAfterCreate(UUID roleId) {
		try {
			gatewaySyncClient.sync(roleId);
		} catch (GatewaySyncException e) {
			throw new ApiException(HttpStatus.BAD_GATEWAY, ErrorCode.KEYCLOAK_SYNC_FAILED,
					"Role created. " + e.getMessage() + " Retry with POST /admin/v1/roles/" + roleId + "/sync.");
		}
	}

	/** A blank optional description means none. */
	private String emptyToNull(String text) {
		if (text == null || text.isBlank()) {
			return null;
		}
		return text;
	}

	// Also used by RoleMenuService, so both give the same text
	static ApiException notFound(UUID id) {
		return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.ROLE_NOT_FOUND, "No role with id " + id + ".");
	}

	// Also used by RoleMenuService, so both give the same text
	static ApiException systemRole(String name) {
		return new ApiException(HttpStatus.CONFLICT, ErrorCode.SYSTEM_ROLE_IMMUTABLE,
				"'" + name + "' is a system role and can't be changed or deleted.");
	}

	private ApiException roleInUse(String name) {
		return new ApiException(HttpStatus.CONFLICT, ErrorCode.ROLE_IN_USE, "'" + name + "' is still held by at least"
				+ " one user (active or not). Remove it from those users first. Nothing was deleted.");
	}

	private ApiException duplicateName(String name) {
		return new ApiException(HttpStatus.CONFLICT, ErrorCode.DUPLICATE_ROLE_NAME,
				"A role named '" + name + "' already exists.");
	}
}
