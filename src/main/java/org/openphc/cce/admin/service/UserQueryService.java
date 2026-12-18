package org.openphc.cce.admin.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.openphc.cce.admin.api.PageParams;
import org.openphc.cce.admin.client.KeycloakClient;
import org.openphc.cce.admin.dto.RoleResponse;
import org.openphc.cce.admin.dto.UserResponse;
import org.openphc.cce.admin.dto.UserRoleItem;
import org.openphc.cce.admin.entity.User;
import org.openphc.cce.admin.entity.UserStatus;
import org.openphc.cce.admin.error.ApiException;
import org.openphc.cce.admin.error.ErrorCode;
import org.openphc.cce.admin.repository.UserRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;

/** Users: one page with search and filters, and one user. */
@Service
public class UserQueryService {

	private final UserRepository userRepository;
	private final EntityManager entityManager;
	private final RoleCatalog roleCatalog;
	private final KeycloakClient keycloakClient;

	public UserQueryService(UserRepository userRepository, EntityManager entityManager, RoleCatalog roleCatalog,
			KeycloakClient keycloakClient) {
		this.userRepository = userRepository;
		this.entityManager = entityManager;
		this.roleCatalog = roleCatalog;
		this.keycloakClient = keycloakClient;
	}

	/** One page of users, A to Z by username, matching every filter given; a filter left out matches all. */
	@Transactional(readOnly = true)
	public Page<UserResponse> list(String q, UserStatus status, UUID roleId, String facilityScope,
			PageParams params) {
		// The same conditions serve the page and the count
		StringBuilder where = new StringBuilder(" WHERE 1 = 1");
		Map<String, Object> values = new HashMap<>();

		String search = trimToNull(q);
		if (search != null) {
			where.append(" AND (lower(u.username) LIKE :q ESCAPE '!' OR lower(u.firstName) LIKE :q ESCAPE '!'"
					+ " OR lower(u.lastName) LIKE :q ESCAPE '!' OR lower(u.email) LIKE :q ESCAPE '!')");
			values.put("q", "%" + escapeLike(search.toLowerCase(Locale.ROOT)) + "%");
		}
		if (status != null) {
			where.append(" AND u.status = :status");
			values.put("status", status);
		}
		// Who holds which role lives in Keycloak: one call per role of ours, never one per user
		Map<String, List<UserRoleItem>> rolesByKeycloakId = rolesByKeycloakId();
		if (roleId != null) {
			List<String> holders = holdersOf(roleId, rolesByKeycloakId);
			if (holders.isEmpty()) {
				// Nobody holds it (or it is not one of our roles): an empty page, without asking the database
				return new PageImpl<>(new ArrayList<>(), PageRequest.of(params.page() - 1, params.pageSize()), 0);
			}
			where.append(" AND u.keycloakId IN :holders");
			values.put("holders", holders);
		}
		if (facilityScope != null) {
			where.append(" AND u.facilityScope = :facilityScope");
			values.put("facilityScope", facilityScope);
		}

		TypedQuery<Long> countQuery = entityManager.createQuery("SELECT count(u) FROM User u" + where, Long.class);
		TypedQuery<User> pageQuery = entityManager.createQuery(
				"SELECT u FROM User u" + where + " ORDER BY u.username", User.class);
		for (Map.Entry<String, Object> value : values.entrySet()) {
			countQuery.setParameter(value.getKey(), value.getValue());
			pageQuery.setParameter(value.getKey(), value.getValue());
		}
		// Pages are counted from 1 in our API
		pageQuery.setFirstResult((params.page() - 1) * params.pageSize());
		pageQuery.setMaxResults(params.pageSize());

		List<User> users = pageQuery.getResultList();
		long total = countQuery.getSingleResult();

		List<UserResponse> items = new ArrayList<>();
		for (User user : users) {
			items.add(UserResponse.of(user, rolesOf(user, rolesByKeycloakId)));
		}
		return new PageImpl<>(items, PageRequest.of(params.page() - 1, params.pageSize()), total);
	}

	@Transactional(readOnly = true)
	public UserResponse get(UUID id) {
		Optional<User> found = userRepository.findById(id);
		if (found.isEmpty()) {
			throw notFound(id);
		}
		User user = found.get();
		return UserResponse.of(user, rolesOfOne(user));
	}

	/** Each Keycloak user id with the roles of ours it holds, A to Z by name (the catalog comes sorted). */
	private Map<String, List<UserRoleItem>> rolesByKeycloakId() {
		Map<String, List<UserRoleItem>> roles = new HashMap<>();
		for (RoleResponse role : roleCatalog.all()) {
			for (String keycloakId : keycloakClient.listUserIdsWithRealmRole(role.name())) {
				List<UserRoleItem> held = roles.get(keycloakId);
				if (held == null) {
					held = new ArrayList<>();
					roles.put(keycloakId, held);
				}
				held.add(UserRoleItem.of(role));
			}
		}
		return roles;
	}

	/** The Keycloak user ids that hold the role with this id. */
	private List<String> holdersOf(UUID roleId, Map<String, List<UserRoleItem>> rolesByKeycloakId) {
		List<String> holders = new ArrayList<>();
		for (Map.Entry<String, List<UserRoleItem>> entry : rolesByKeycloakId.entrySet()) {
			for (UserRoleItem role : entry.getValue()) {
				if (role.id().equals(roleId)) {
					holders.add(entry.getKey());
				}
			}
		}
		return holders;
	}

	/** One user's roles from the map; a user holding none of ours gets an empty list. */
	private List<UserRoleItem> rolesOf(User user, Map<String, List<UserRoleItem>> rolesByKeycloakId) {
		List<UserRoleItem> held = rolesByKeycloakId.get(user.getKeycloakId());
		if (held == null) {
			return new ArrayList<>();
		}
		return held;
	}

	/** One user's roles, read from that user's realm roles in Keycloak, A to Z by name. */
	private List<UserRoleItem> rolesOfOne(User user) {
		List<UserRoleItem> roles = new ArrayList<>();
		for (RoleResponse role : roleCatalog.heldBy(user.getKeycloakId())) {
			roles.add(UserRoleItem.of(role));
		}
		return roles;
	}

	/** In LIKE, % and _ are wildcards and ! is our escape mark; a ! before each makes them plain characters. */
	private String escapeLike(String text) {
		return text.replace("!", "!!").replace("%", "!%").replace("_", "!_");
	}

	/** A blank search means no search. */
	private String trimToNull(String text) {
		if (text == null || text.isBlank()) {
			return null;
		}
		return text.trim();
	}

	// Also used by the services that change a user, so all give the same text
	static ApiException notFound(UUID id) {
		return new ApiException(HttpStatus.NOT_FOUND, ErrorCode.USER_NOT_FOUND, "No user with id " + id + ".");
	}
}
