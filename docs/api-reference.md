# cce-admin-service — API Reference

## 1. Overview

| Property | Value |
|----------|-------|
| **Base path** | `/admin/v1` |
| **Base URL, direct (iteration 1)** | `http://localhost:8085/admin/v1` |
| **Base URL, through the local gateway (S13)** | `http://localhost:8095/admin/v1` |
| **Protocol** | HTTP |
| **Content Type** | `application/json` |
| **Response Format** | `application/json` |
| **Authentication** | `Authorization: Bearer <JWT>` on every endpoint except health and the API docs |
| **API docs** | Swagger UI `/swagger-ui.html`, OpenAPI spec `/v3/api-docs` (no token needed) |

> Two layers check every call. The **gateway** validates the JWT and checks the caller's role
> against `api_permissions` (which role may call which method + URL). **This service** validates
> the JWT again and requires the caller to be a local user with status `ACTIVE`; it does no
> per-URL role check of its own (ARCHITECTURE.md §8). Locally the service can be called directly
> on :8085; the examples below do that.

## 2. Conventions

### 2.1 Response envelope

Every response except health uses one envelope (B-03):

```json
{ "data": { } }
```

```json
{ "data": [ ], "pagination": { "page": 1, "pageSize": 20, "total": 57 } }
```

```json
{ "error": { "code": "ROLE_NOT_FOUND", "message": "…" } }
```

- `pagination` is present only on paginated lists; a non-list result has no `pagination` key.
- `GET /admin/v1/health` is the one endpoint **not** wrapped (§3.1).
- `204 No Content` responses have no body.

### 2.2 Pagination

Used by `GET /users` and `GET /roles` (B-04).

| Query param | Default | Rule |
|-------------|---------|------|
| `page` | `1` | Starts at 1. `page=0` → 400 `VALIDATION_ERROR` |
| `pageSize` | `20` | Max 100. `pageSize=101` → 400 `VALIDATION_ERROR` (not silently capped) |

### 2.3 Full-set replace

`PUT /users/{id}/roles`, `PUT /roles/{id}/menus` and `PUT /roles/{id}/permissions` take the
**full new set**. The service works out what was added and removed. Sending the set the resource
already has → `200`, nothing written, no audit row, no Keycloak or gateway call.

### 2.4 Identifiers

| Resource | `id` type |
|----------|-----------|
| User, role, menu | UUID |
| Permission row (`api_permissions`) | Number (`Long`) — the gateway's table shape (D1). Row ids change on every save (S11 rule e) |

### 2.5 Check order

Every mutating endpoint runs its read-only checks first, in a fixed order; the first failure
stops the request and **nothing is written** until all checks pass. The order per endpoint is
listed in §3.

### 2.6 Audit

Every successful change writes **exactly one** `audit_log` row in the same transaction (B-50). A
request that changes nothing (same set, same status) writes none. Action names are listed per
endpoint; their `before` / `after` content is in the [Data Dictionary](data-dictionary.md).

---

## 3. Endpoints

All paths below are relative to `/admin/v1`, except the API docs.

### 3.0 Endpoint summary

| Method | Path | Sub-task | Success | Audit action | Outside call |
|--------|------|----------|---------|--------------|--------------|
| GET | `/health` | S1 | 200 | — | — |
| GET | `/me` | S12 | 200 | — | — |
| GET | `/me/menus` | S12 | 200 | — | — |
| GET | `/users` | S9 | 200 | — | — |
| POST | `/users` | S8 | 201 | `USER_CREATED` | Keycloak |
| GET | `/users/{id}` | S9 | 200 | — | — |
| PUT | `/users/{id}` | S9 | 200 | `USER_UPDATED` | Keycloak (not when only `facilityScope` changes) |
| PATCH | `/users/{id}/status` | S10 | 200 | `USER_ACTIVATED` / `USER_DEACTIVATED` / `USER_LOCKED` | Keycloak |
| PUT | `/users/{id}/roles` | S10 | 200 | `USER_ROLES_UPDATED` | Keycloak |
| POST | `/users/{id}/reset-password` | S10 | 204 | `USER_PASSWORD_RESET` | Keycloak |
| GET | `/roles` | S6 | 200 | — | — |
| POST | `/roles` | S6 | 201 | `ROLE_CREATED` | Gateway sync |
| GET | `/roles/{id}` | S6 | 200 | — | — |
| PUT | `/roles/{id}` | S6 | 200 | `ROLE_UPDATED` | — |
| DELETE | `/roles/{id}` | S6 | 204 | `ROLE_DELETED` | Gateway sync |
| GET | `/roles/{id}/menus` | S7 | 200 | — | — |
| PUT | `/roles/{id}/menus` | S7 | 200 | `ROLE_MENUS_UPDATED` | — |
| GET | `/roles/{id}/permissions` | S11 | 200 | — | — |
| PUT | `/roles/{id}/permissions` | S11 | 200 | `ROLE_PERMISSIONS_UPDATED` | Gateway sync |
| POST | `/roles/{id}/sync` | S11 | 204 | — | Gateway sync |
| GET | `/menus` | S5 | 200 | — | — |
| POST | `/menus` | S5 | 201 | `MENU_CREATED` | — |
| PUT | `/menus/{id}` | S5 | 200 | `MENU_UPDATED` | — |
| DELETE | `/menus/{id}` | S5 | 204 | `MENU_DELETED` | — |

Half-done Keycloak/DB changes also write a `*_FAILED` audit row in its own transaction — see §5.4.

Every protected endpoint can also return 401 `UNAUTHENTICATED` and 403 `FORBIDDEN` (§5), and any
endpoint can return 500 `INTERNAL_ERROR`. These are not repeated in each table below.

---

### 3.1 Health and API docs

#### GET /admin/v1/health

No token. Not wrapped in the envelope (B-05 shows the bare body; `db` is added for "best-effort
DB status").

| Situation | Status | Body |
|-----------|--------|------|
| App up, DB reachable | 200 | `{"status":"UP","db":"UP"}` |
| App up, DB down | 200 | `{"status":"UP","db":"DOWN"}` — answered within 3s |

DB down is still 200: the app is up, and a 503 would make an orchestrator restart a healthy app
during a DB blip (S1).

#### GET /swagger-ui.html · GET /v3/api-docs

No token. Swagger UI and the OpenAPI 3 spec; every endpoint in this document is listed there,
exactly the PRD's 24 (`ApiDocsE2E`, S13). Only the success answers are described there; Swagger UI
shows the error answers as "Undocumented", and they are listed in §5 instead (describing them in the
spec is left for iteration 2). The spec declares a Bearer JWT for every endpoint except health, so Swagger UI
has an **Authorize** button: paste a token once and "Try it out" sends it (S2a).

---

### 3.2 Current user

Both endpoints read the caller's roles from Keycloak (the user's realm role mappings, only the
realm roles marked `cceAdmin=true`, since S16), **not** from the token, so a role change shows on the
caller's next request with the same token (S12). Neither writes an audit row or calls the gateway.
Keycloak not reachable → 502 `KEYCLOAK_SYNC_FAILED` `Keycloak error: <reason>.` The caller is the local user whose `keycloak_id` is the
token's `sub`; an INACTIVE or LOCKED caller gets the S3 `403` before either endpoint runs.

Through the gateway, a role needs a `GET` row for each: new roles get `GET /admin/v1/me/**`, which
opens both (S6, S12). A role saved earlier with only `GET /admin/v1/me/menus` gets `403` from the
gateway on `/me` until an admin adds `/admin/v1/me` or changes the row to `/admin/v1/me/**` (S11).

#### GET /me

The caller's profile (B-20).

**Response 200:**

```json
{
  "data": {
    "id": "0b6f9a52-3c1e-4d7a-9f0e-2a4c8e1d5b73",
    "username": "superadmin",
    "email": "superadmin@cce.local",
    "firstName": "Super",
    "lastName": "Admin",
    "roles": ["SUPER_ADMIN"],
    "facilityScope": null
  }
}
```

`roles` = names of the caller's roles in Keycloak (ours only; `default-roles-cce` and gateway capability roles are left out), A→Z; `[]` if the user has none. `email`, `firstName`,
`lastName` are added to the PRD's shape so a console header can show a name (S12 rule a). `status`
and `lastLoginAt` are not returned: only an ACTIVE user gets here, and the security filter has just
moved `lastLoginAt` to this login.

#### GET /me/menus

The menu tree for the union of the caller's roles (B-21). A console builds its sidebar from it.

| Rule | Source |
|------|--------|
| Union of the menus of all the caller's roles; each menu once. Roles and their menus from Keycloak: each role's menus are inside its realm role (S15, S16) | B-21 |
| A realm role that isn't ours (no `cceAdmin=true`) adds no menus | S16 |
| `DETAIL` items nested under their `NAV` parent in `children` | B-21 |
| Sorted by `sortOrder`, then `key`, both for the NAV list and inside each `children` | B-21, S12 rule e |
| Inactive menus not returned; an inactive NAV hides its DETAIL children too | B-21, S12 rule c |
| An inactive DETAIL under an active NAV is not returned; the NAV is, with `children: []` | S12 rule c |
| A DETAIL is returned only if its parent NAV is also in the result | S12 rule b |
| Roles with no menus (e.g. SUPER_ADMIN) → `200` with `data: []`; not an error | D6 |

SUPER_ADMIN has no menus on purpose: the 12 menus are `cce-insights-ui` screens, and the admin
console's sidebar is fixed in its own code (S2). SUPER_ADMIN is a system role, so its menus can't be
changed (S7, 409). A super admin who also needs `cce-insights-ui` gets a second role with menus; the
union then shows that role's menus.

**Response 200:**

```json
{
  "data": [
    {
      "id": "5d1c…",
      "key": "dashboard",
      "label": "Dashboard",
      "path": "/",
      "icon": "ChartBarIcon",
      "type": "NAV",
      "children": []
    },
    {
      "id": "8a27…",
      "key": "compliance",
      "label": "Compliance",
      "path": "/compliance",
      "icon": "ClipboardDocumentCheckIcon",
      "type": "NAV",
      "children": [
        {
          "id": "c4e0…",
          "key": "protocol-detail",
          "label": "Protocol analytics",
          "path": "/compliance/protocols/:id",
          "icon": null,
          "type": "DETAIL",
          "children": []
        }
      ]
    }
  ]
}
```

Menu keys, labels and icon values come from the default menus (D14 working default; icon = Heroicon
name from `cce-insights-ui` `Sidebar.tsx`), created in Keycloak at startup since S15. Exact values:
data dictionary §2.1; how a menu is kept in Keycloak: data dictionary §8.4.

---

### 3.3 Users

#### GET /users

List users with filters and paging (B-30, B-04).

| Query param | Rule |
|-------------|------|
| `page`, `pageSize` | §2.2 |
| `q` | Case-insensitive "contains" on username, firstName, lastName, email. Blank = no search. `%` and `_` are plain characters (escaped in `LIKE`) |
| `status` | `ACTIVE` / `INACTIVE` / `LOCKED`; any other value → 400 `VALIDATION_ERROR` (`Invalid request: status has an invalid value.`) |
| `roleId` | Users holding that role; an unknown id → empty list; not a UUID → 400 |
| `facilityScope` | Exact, case-sensitive match |

Filters combine with AND. Sorted by username A→Z. INACTIVE and LOCKED users are included unless
`status` is given. Each user's `roles` are A→Z by name; they come from Keycloak, one call per role of ours (S16).

**Response 200:**

```json
{
  "data": [
    {
      "id": "7c3e…",
      "username": "alice",
      "email": "alice@example.org",
      "firstName": "Alice",
      "lastName": "Otieno",
      "status": "ACTIVE",
      "roles": [{ "id": "a91f…", "name": "FACILITY_ADMIN", "displayName": "Facility admin" }],
      "facilityScope": null,
      "lastLoginAt": "2026-11-20T09:14:03Z",
      "createdAt": "2026-11-19T15:02:47Z"
    }
  ],
  "pagination": { "page": 1, "pageSize": 20, "total": 1 }
}
```

`lastLoginAt` is taken from the token's `auth_time` on the user's requests (D7); `null` until the
user first reaches this service after a browser login.

#### POST /users

Create a user: Keycloak account, realm roles and local row in one call (B-31, S8).

**Request body:**

| Field | Type | Required | Rule |
|-------|------|----------|------|
| `username` | string | Yes | Trimmed and lowercased (as Keycloak stores it), then 3–255 characters; unique; can never change afterwards |
| `email` | string | Yes | Trimmed and lowercased; valid email; max 255; unique case-insensitively |
| `firstName` | string | Yes | Not blank; max 255; capitals kept |
| `lastName` | string | Yes | Not blank; max 255; capitals kept |
| `facilityScope` | string | No | Stored only, not enforced (PRD) |
| `roleIds` | UUID[] | Yes | At least one; no `null` item; every id must exist; the same id twice counts once. System roles (e.g. `SUPER_ADMIN`) can be given like any other |

`firstName` and `lastName` are required because Keycloak 26's default user profile needs them for
login; without them the user would be created but could not log in (S8 rule g).

There is **no password field**. A `password` in the body is ignored and never sent to Keycloak.
The Keycloak account is created with the required action `UPDATE_PASSWORD`; the admin sends the
link with reset password (S8 rule a, B-36). A new user is always `ACTIVE`.

**Flow:**

```
0. Checks, DB only: body valid? roles exist? email / username free?   no → 400 / 409, Keycloak not called
1. Keycloak: create account                                           fails → nothing created
2. Keycloak: assign realm roles                                      ─┐ fails → delete the Keycloak
3. DB, one transaction: users + audit USER_CREATED                   ─┘ account once, record, 502
4. 201 Created
```

**Responses:**

| Status | Code | When |
|--------|------|------|
| 201 | — | Created. Body: `{id, username, email, status:"ACTIVE", roles}`, `roles` = `[{id, name, displayName}]` A→Z by name |
| 400 | `VALIDATION_ERROR` | Missing or blank username, email, firstName or lastName; too short / too long; bad email; `roleIds: []` or a `null` in it; unknown `roleId` (all named) — Keycloak not called |
| 409 | `EMAIL_IN_USE` | Email already in `users` (any case) — checked before the username; Keycloak not called |
| 409 | `USERNAME_IN_USE` | Username already in `users` — Keycloak not called |
| 400 | `VALIDATION_ERROR` | Keycloak refused a value (its user-profile rules, e.g. `<` in a name) — nothing created, no audit |
| 409 | `EMAIL_IN_USE` | Keycloak already has an account with this username or email (S8 rule c message, §5.3) — nothing created, no audit |
| 502 | `KEYCLOAK_SYNC_FAILED` | Keycloak could not create the account — nothing changed, no audit, WARN log (§5.4) |
| 502 | `KEYCLOAK_SYNC_FAILED` | Assigning the realm roles or saving the user failed — the Keycloak account is deleted once, `USER_CREATE_FAILED` recorded (§5.4) |

Each Keycloak call is made at most once per request; nothing is retried (B-32).

Known edge, accepted: two admins creating the same username or email at the same moment both
pass the checks; Keycloak lets only the first through, so the second gets the rule c 409, whose
text says the account is unknown to this service.

#### GET /users/{id}

One user, same fields as a `GET /users` item (B-33).

| Status | Code | When |
|--------|------|------|
| 200 | — | Found |
| 404 | `USER_NOT_FOUND` | Unknown id |

#### PUT /users/{id}

Edit profile fields (B-33, S9). The body is the **whole profile**, not a partial update (S9 rule g).

**Request body:**

| Field | Type | Required | Rule |
|-------|------|----------|------|
| `firstName` | string | Yes | Not blank; sent to Keycloak |
| `lastName` | string | Yes | Not blank; sent to Keycloak |
| `email` | string | Yes | Not blank; unique case-insensitively; sent to Keycloak |
| `facilityScope` | string | No | Our DB only; `null` clears it; changing only this calls no Keycloak |
| `username` | string | No | Cleaned like `email`; same as now (e.g. `Alice` for `alice`) → ignored; different → 400 `VALIDATION_ERROR` |

`email` is trimmed and lowercased, as on create. Names and email max 255. Works for INACTIVE and
LOCKED users, and on the caller's own profile.

**Order:** open DB transaction → same values as now? then 200 with nothing written, no Keycloak, no
audit → email taken by another user? 409 → update the row (flushed, so a duplicate email fails here,
also in a race) → Keycloak `updateUser`, only if email or a name changed → audit → commit. Two edits
of the same user wait on each other at the row write, so both sides end with the later one.

| Status | Code | When |
|--------|------|------|
| 200 | — | Updated (or nothing to change); body = the whole user, as `GET /users/{id}`; audit `USER_UPDATED` `{firstName, lastName, email, facilityScope}` before/after |
| 400 | `VALIDATION_ERROR` | `firstName`, `lastName` or `email` missing, blank or over 255; bad email; different `username` — DB and Keycloak unchanged |
| 400 | `VALIDATION_ERROR` | Keycloak refused a value — DB rolled back, no audit |
| 404 | `USER_NOT_FOUND` | Unknown id |
| 409 | `EMAIL_IN_USE` | Email used by another user (also two edits racing); Keycloak not called |
| 409 | `EMAIL_IN_USE` | Keycloak has the email on an account this service doesn't know — DB rolled back, no audit |
| 502 | `KEYCLOAK_SYNC_FAILED` | Keycloak update failed → DB rolled back, nothing changed, no audit, WARN log |
| 502 | `KEYCLOAK_SYNC_FAILED` | Our side failed after Keycloak took the change → `USER_UPDATE_FAILED` recorded, no undo |

#### PATCH /users/{id}/status

Change status, mirrored to Keycloak (B-34, S10).

**Request body:** `{ "status": "ACTIVE" | "INACTIVE" | "LOCKED" }`

| Status change | Keycloak | Role mappings | Audit |
|---------------|----------|---------------|-------|
| → `INACTIVE` | `enabled = false` | kept (re-activation restores access) | `USER_DEACTIVATED` |
| → `LOCKED` | `enabled = false` (same as INACTIVE; only the label differs) | kept | `USER_LOCKED` |
| → `ACTIVE` | `enabled = true` | unchanged | `USER_ACTIVATED` |
| `INACTIVE` ↔ `LOCKED` | **not called** (the account is closed either way) | kept | `USER_LOCKED` / `USER_DEACTIVATED` |

Keycloak is called only when the account opens or closes. Audit before/after: `{status}`. The user
row is locked first, so a second change of the same user waits and then sees the first one's result.
An INACTIVE or LOCKED user's still-valid token gets 403 `FORBIDDEN` from this service on the next
request (B-12). Users are never hard-deleted. Our LOCKED is an admin's label, not Keycloak's
temporary brute-force lock.

| Status | Code | When |
|--------|------|------|
| 200 | — | Changed. Body = the whole user, as `GET /users/{id}` |
| 200 | — | Same status as now → no Keycloak call, no audit |
| 400 | `VALIDATION_ERROR` | Status missing (`Invalid request: status must not be null.`) or not one of the three (bad JSON message); caller changing their own status (`You can't change your own status. Ask another administrator.`) |
| 404 | `USER_NOT_FOUND` | Unknown id |
| 502 | `KEYCLOAK_SYNC_FAILED` | Keycloak call failed → nothing changed, no audit, WARN log |
| 502 | `KEYCLOAK_SYNC_FAILED` | Our side failed after Keycloak changed → `USER_STATUS_UPDATE_FAILED` recorded, no undo |

#### PUT /users/{id}/roles

Replace the user's role set (B-35, S10; full-set replace §2.3).

**Request body:** `{ "roleIds": ["…", "…"] }`

The service assigns in Keycloak only the roles added and removes only the roles taken away; the
rest are untouched. Example: `[A, B]` → `[B, C]` assigns C, removes A. Added roles are given first,
so a change left half done means too many roles for a moment, never too few. A role the user already
has in Keycloak is skipped; removing one Keycloak doesn't have counts as done. Repeated ids count
once. Works for INACTIVE and LOCKED users; `SUPER_ADMIN` is given and taken like any role. The user
row is locked first: ten identical requests at once give one change and ten 200s.
Audit before/after: `{roles: [names A–Z]}`.

| Status | Code | When |
|--------|------|------|
| 200 | — | Changed (or the same set: nothing done, no audit). Body = the whole user, as `GET /users/{id}` |
| 400 | `VALIDATION_ERROR` | `[]` or a `null` item; unknown `roleId` (`Unknown role id(s): <ids>. Nothing was changed.`); the caller's own roles (`You can't change your own roles. Ask another administrator.`) |
| 404 | `USER_NOT_FOUND` | Unknown id |
| 502 | `KEYCLOAK_SYNC_FAILED` | First Keycloak call failed → nothing changed, no audit, WARN log |
| 502 | `KEYCLOAK_SYNC_FAILED` | Assign succeeded, then remove or our save failed → Keycloak partly changed, `USER_ROLES_UPDATE_FAILED` recorded with the failed step |

#### POST /users/{id}/reset-password

Trigger Keycloak's password-reset email (execute-actions email with `UPDATE_PASSWORD`). No body.
No password ever passes through the service (B-36).

| Status | Code | When |
|--------|------|------|
| 204 | — | Email triggered; audit `USER_PASSWORD_RESET` `{email, actions: ["UPDATE_PASSWORD"]}` |
| 400 | `VALIDATION_ERROR` | User not ACTIVE — `Activate the user first.` (Keycloak not called) |
| 404 | `USER_NOT_FOUND` | Unknown id |
| 502 | `KEYCLOAK_SYNC_FAILED` | Keycloak call failed; no audit; WARN log |

An admin may reset their own password. No link lifespan or redirect is passed: Keycloak's realm
defaults apply. If the audit insert fails after Keycloak sent the email, the answer is 500; nothing
is half done between the two systems.

> Locally, Keycloak sends the email to Mailpit (docker compose), so a real reset returns 204 and
> the email can be read at <http://localhost:8025>. Without Mailpit the reset returns 502. Tests
> mock Keycloak.

---

### 3.4 Roles

#### GET /roles

Paginated list (§2.2), A to Z by `name`. Only Keycloak realm roles marked `cceAdmin=true` are listed
(since S16); other realm roles (`default-roles-cce`, gateway capability roles such as
`COLLECTOR_EVENTS_WRITE`) are not (D11, D15 rule 1). Ids are Keycloak role ids. Each item is a `RoleResponse`:
`id`, `name`, `displayName`, `description` (null if none), `isSystem`, `createdAt`, `updatedAt`.

#### GET /roles/{id}

| Status | Code | When |
|--------|------|------|
| 200 | — | Found; the same `RoleResponse` |
| 404 | `ROLE_NOT_FOUND` | Unknown id |

#### POST /roles

Create a role (B-40, S6).

**Request body:**

| Field | Type | Required | Rule |
|-------|------|----------|------|
| `name` | string | Yes | UPPER_SNAKE_CASE (`^[A-Z][A-Z0-9_]*$`), max 100. **Can never change** |
| `displayName` | string | Yes | Not blank, max 255 |
| `description` | string | No | No limit; blank is stored as none |

An `isSystem` field in the body is ignored; created roles are always `isSystem=false`.

**Order:**

```
1. Validate the body                                           no  → 400 VALIDATION_ERROR
2. name already one of our roles?                              yes → 409 DUPLICATE_ROLE_NAME
3. name already a permission_name in api_permissions?          yes → 409 DUPLICATE_ROLE_NAME (D11 message)
4. name already any other Keycloak realm role?                 yes → 409 DUPLICATE_ROLE_NAME
                                                                     "Keycloak already has a role named …"
5. Keycloak: create realm role <NAME> with its attributes (cceAdmin, displayName, description,
   isSystem, createdAt, updatedAt)                                                   (D15 rule 4)
   (another request created the name in between → 409, nothing saved)
6. One transaction: default permission row (<NAME>, GET, /admin/v1/me/**)
   + audit ROLE_CREATED                                                             (D4, D6, S12)
                                                               fails → realm role deleted once, 500
7. Commit, then gateway sync → the gateway writes the realm role's description
                                                               fails → 502, role stays saved (D3)
8. 201 Created with the role
```

The sync runs only after the commit: the gateway reads the table over its own connection and would
not see uncommitted rows. Locally, the stand-in gateway (developer-setup §10.1) answers the sync.

| Status | Code | When |
|--------|------|------|
| 201 | — | Created and synced; body = `RoleResponse` |
| 400 | `VALIDATION_ERROR` | Bad name format or length, missing / blank / too long `displayName` |
| 409 | `DUPLICATE_ROLE_NAME` | Name taken by a role (also when two requests race: one 201, one 409, never 500), by an existing permission set in the gateway, or by any other Keycloak realm role |
| 502 | `KEYCLOAK_SYNC_FAILED` | Saved, but sync failed — `Role created. <cause> Retry with POST /admin/v1/roles/<id>/sync.` (the real id) |

#### PUT /roles/{id}

Edit `displayName` and `description` only (B-40, D9). No Keycloak call, no gateway sync. The body is
the complete editable part: `displayName` required (not blank, max 255); a left-out `description`
means none. Sending the same values as now → `200`, nothing written, no audit row.

| Body `name` | Result |
|-------------|--------|
| absent | allowed |
| same as the current name | allowed (ignored) |
| different from the current name | 400 `VALIDATION_ERROR` |
| other unknown fields | ignored |

**Check order:**

```
0. Body valid?         no  → 400 VALIDATION_ERROR
1. Role exists?        no  → 404 ROLE_NOT_FOUND
2. System role?        yes → 409 SYSTEM_ROLE_IMMUTABLE   (any change, even displayName, even the same values)
3. Name differs?       yes → 400 VALIDATION_ERROR        (D9 message)
4. Same values?        yes → 200, nothing written
5. Save + audit ROLE_UPDATED (before/after)  → 200 with the updated role
```

System is checked before name, so a rename of SUPER_ADMIN gets 409, not a 400 implying the display
name could be edited.

#### DELETE /roles/{id}

Delete a role that no user holds (B-40, D10; on Keycloak since S16, D15 rule 5).

```
Checks (read only, first failure stops):
 1. Role exists (realm role with that id, ours)?         no  → 404 ROLE_NOT_FOUND
 2. System role?                                         yes → 409 SYSTEM_ROLE_IMMUTABLE
 3. Any Keycloak user holds the realm role?              yes → 409 ROLE_IN_USE
    (enabled or not; also users made outside this service)

Write (one DB transaction):
 4. delete api_permissions WHERE permission_name = role name
 5. audit ROLE_DELETED, before = {role, menus (keys, read from Keycloak), permissions}
 6. Keycloak: delete the realm role; its menus go with it (a failure rolls 4–5 back → 502)

After commit:
 7. Gateway sync → the gateway drops the role's rules
 8. 204 No Content
```

INACTIVE users count as "in use": their roles are kept for re-activation, so the admin must first
remove the role from them.

| Status | Code | When |
|--------|------|------|
| 204 | — | Deleted and synced |
| 404 | `ROLE_NOT_FOUND` | Unknown id |
| 409 | `SYSTEM_ROLE_IMMUTABLE` | System role |
| 409 | `ROLE_IN_USE` | Held by any Keycloak user |
| 502 | `KEYCLOAK_SYNC_FAILED` | Deleted, but sync failed (D10 message, §5.4; the gateway's reason is in the WARN log). `/roles/{id}/sync` can't be used (the role is gone); the gateway keeps the role's rules until the next successful sync of **any** role |

---

### 3.5 Role → menus

Role → menu is a soft control: no gateway call (S7). Since S15 a role's menus are kept in Keycloak,
inside the role's realm role (data dictionary §8.4); since S16 the role is found by its id, which is
that realm role's id. A realm role that isn't ours → 404 `ROLE_NOT_FOUND`.

#### GET /roles/{id}/menus

**Response 200:** a flat list of `{id, key, label, type, parentId}`, in sidebar order (`sortOrder`,
then `key`). A role without menus → `data: []`.

```json
{
  "data": [
    { "id": "5d1c…", "key": "dashboard", "label": "Dashboard", "type": "NAV", "parentId": null },
    { "id": "8a27…", "key": "compliance", "label": "Compliance", "type": "NAV", "parentId": null }
  ]
}
```

| Status | Code | When |
|--------|------|------|
| 400 | `VALIDATION_ERROR` | `id` is not a UUID |
| 404 | `ROLE_NOT_FOUND` | Unknown role |
| 502 | `KEYCLOAK_SYNC_FAILED` | Keycloak can't be reached: `Keycloak error: <reason>.` |

#### PUT /roles/{id}/menus

**Request body:** `{ "menuIds": ["…", "…"] }` — full new set (§2.3).

| Rule | Detail |
|------|--------|
| `menuIds` missing (`{}`) or a `null` in it | 400 — never read as "no menus" |
| Duplicate ids | Treated as one |
| Empty list | Allowed — the role's users see an empty sidebar (D6) |
| Inactive menus | Can be assigned; `/me/menus` hides them |
| DETAIL without its NAV parent | Saved, with a warning in `data.warnings` (B-41). The warning is shown on every save while it holds, also when nothing changed |
| System role | 409 `SYSTEM_ROLE_IMMUTABLE` |
| Only the difference is written | New menus are added to the realm role first, then the old ones are taken out; menus that stay are not touched |
| Same save sent twice at once (double click) | The save takes a Postgres advisory lock on the role id (S16), so the second waits, finds the same set and answers `200` without an audit row |
| Two admins at once (known, accepted) | A save racing a delete of the same role can answer `500`, and one racing a delete of one of its menus `502`; repeating the request gives the right answer |

**Check order** (first failure stops; nothing is written until all pass):

```
0. Body: menuIds present, no null, every item a UUID   no  → 400 VALIDATION_ERROR
1. Role exists?                                        no  → 404 ROLE_NOT_FOUND
2. System role?                                        yes → 409 SYSTEM_ROLE_IMMUTABLE (even with unknown ids)
3. Every menu id exists?                               no  → 400 VALIDATION_ERROR naming them
4. Same set as now?                                    yes → 200, nothing written, no audit
5. Add new menus to the realm role, take out removed ones, audit ROLE_MENUS_UPDATED → 200
```

The reply's `menus` are the saved set in sidebar order (as `GET`).

**Response 200:**

```json
{
  "data": {
    "menus": [
      { "id": "5d1c…", "key": "dashboard", "label": "Dashboard", "type": "NAV", "parentId": null },
      { "id": "e2b9…", "key": "patient-detail", "label": "Patient detail", "type": "DETAIL", "parentId": "91d4…" }
    ],
    "warnings": [
      "DETAIL 'patient-detail' given without its parent 'patients'; users get it only if another of their roles gives 'patients'."
    ]
  }
}
```

| Status | Code | When |
|--------|------|------|
| 200 | — | Saved; audit `ROLE_MENUS_UPDATED` with menu keys before/after. Same set → no audit |
| 400 | `VALIDATION_ERROR` | `menuIds` missing or containing `null`; an item or the URL `id` not a UUID; unknown menu id (the message names the ids) |
| 404 | `ROLE_NOT_FOUND` | Unknown role |
| 409 | `SYSTEM_ROLE_IMMUTABLE` | System role |
| 502 | `KEYCLOAK_SYNC_FAILED` | Adding worked but taking out failed: `Menus only partly saved: …` (or `Menus not changed: …` when nothing was added); save the same list again |
| 502 | `KEYCLOAK_SYNC_FAILED` | Keycloak can't be reached: `Keycloak error: <reason>.` |

---

### 3.6 Role → permissions

Role → permission is a hard control: what the gateway lets through (B-42).

#### GET /roles/{id}/permissions

**Response 200:**

```json
{
  "data": [
    {
      "id": 41,
      "httpMethod": "GET",
      "uriPattern": "/admin/v1/me/**",
      "description": null,
      "resourceCategory": null
    }
  ]
}
```

Only the rows named after the role, oldest first (by `id`), which is the order they were saved in.
Rows of other permission sets are never shown. Works for system roles too.

| Status | Code | When |
|--------|------|------|
| 404 | `ROLE_NOT_FOUND` | Unknown role |

#### PUT /roles/{id}/permissions

Replace the role's permissions, then sync to the gateway (B-42, S11).

**Request body:**

```json
{
  "permissions": [
    { "httpMethod": "GET", "uriPattern": "/admin/v1/me/menus", "description": "Load sidebar", "resourceCategory": null },
    { "httpMethod": "GET", "uriPattern": "/admin/v1/users", "description": null, "resourceCategory": null }
  ]
}
```

| Field | Rule |
|-------|------|
| `permissions` | Required; `{}`, `null` or a `null` row → 400. An empty list passes the body check and is refused at step 4 |
| `httpMethod` | Trimmed and upper-cased first (`" get "` → `GET`), then one of `GET`, `POST`, `PUT`, `PATCH`, `DELETE` |
| `uriPattern` | Ends trimmed first, then not blank, starts with `/`, max 512 characters; Ant-style pattern as the gateway matches it |
| `description` | Optional, no length limit (`TEXT`); blank = none |
| `resourceCategory` | Optional, max 255; blank = none |
| `permissionName` | Ignored if sent — rows are always stored under the role's own name (D11) |

The same (method, uriPattern) sent more than once is saved once; the first one in the list is kept
(its description and category win).

**Check order** (first failure stops; nothing written before step 7):

```
1. Body valid? (checked before the service runs)  no  → 400 VALIDATION_ERROR
2. Role exists? An advisory lock on the role id is held until the commit, so a
   second save of the same role (e.g. a double click) waits and sees the saved rows   no  → 404 ROLE_NOT_FOUND
3. System role?                                   yes → 409 SYSTEM_ROLE_IMMUTABLE (even with [])
4. List empty?                                    yes → 400 VALIDATION_ERROR                 (D4)
5. No GET row matching /admin/v1/me/menus?        yes → 400 VALIDATION_ERROR, D6 message     (D6)
6. Same list as now?                              yes → 200 with the current rows; no write, no audit, no sync
7. One transaction: delete rows WHERE permission_name = role name, insert the new rows in the
   order sent with permission_name = role name, audit ROLE_PERMISSIONS_UPDATED → commit    (D11)
8. After the commit: gateway sync → 200, or 502 "Permissions saved. <cause> Retry with POST /admin/v1/roles/<id>/sync."
```

Step 5 uses Ant-style matching (`AntPathMatcher`), like the gateway: `/admin/v1/me/menus`,
`/admin/v1/me/*` and `/admin/v1/**` all count; `POST /admin/v1/me/menus` does not. "Same list"
(step 6) compares method, uriPattern, description and resourceCategory after cleaning, in any
order; a change to a description alone is saved, audited and synced. Use `/sync` to retry a sync.
Rows of other permission sets (e.g. `COLLECTOR_EVENTS_WRITE`) are never touched. The sync runs
only after the commit: the gateway reads the table over its own connection.

**Response 200** — the rows as now stored, the same shape as `GET`; after a save they have new ids,
in the order sent:

```json
{
  "data": [
    { "id": 51, "httpMethod": "GET", "uriPattern": "/admin/v1/me/menus", "description": "Load sidebar", "resourceCategory": null },
    { "id": 52, "httpMethod": "GET", "uriPattern": "/admin/v1/users", "description": null, "resourceCategory": null }
  ]
}
```

| Status | Code | When |
|--------|------|------|
| 200 | — | Saved and synced, or the same list as now (nothing written) |
| 400 | `VALIDATION_ERROR` | Missing list or `null` row; bad method or pattern; value too long; empty list; `/me/menus` row missing |
| 404 | `ROLE_NOT_FOUND` | Unknown role |
| 409 | `SYSTEM_ROLE_IMMUTABLE` | System role |
| 502 | `KEYCLOAK_SYNC_FAILED` | Saved, but sync failed — rows and audit stay; retry with `/sync` (the real id is in the message) |

#### POST /roles/{id}/sync

Re-run the gateway sync by hand (B-43). No body. Writes no audit row (nothing changes in our DB).
Works for system roles too — sync is global: the gateway reloads **all** rows, not just this
role's.

| Status | Code | When |
|--------|------|------|
| 204 | — | Sync OK. No body |
| 404 | `ROLE_NOT_FOUND` | Unknown role; the gateway is not called |
| 502 | `KEYCLOAK_SYNC_FAILED` | `Sync failed. <cause> Retry with POST /admin/v1/roles/<id>/sync.` (the real id) |

---

### 3.7 Menus

The catalog of `cce-insights-ui` screens (B-44, S5). There is no `GET /menus/{id}` (not in the
PRD API table). Since S15 each menu is a role of this service's Keycloak client named `menu:<key>`,
and its `id` is that role's id (data dictionary §8.4). Any of these calls answers **502
`KEYCLOAK_SYNC_FAILED`** `Keycloak error: <reason>.` when Keycloak can't be reached.

#### GET /menus

The whole catalog as a tree: DETAIL items in their NAV parent's `children`, sorted by `sortOrder`
and then by `key` (so two menus with the same `sortOrder` always come out in the same order),
**inactive menus included** (with `isActive`), not paginated. (`/me/menus` is the one that hides
inactive menus.)

Each node: `id`, `key`, `label`, `path`, `icon` (null if none), `type`, `parentId` (null for a NAV),
`sortOrder`, `isActive`, `children` (a NAV's DETAIL menus; `[]` for a DETAIL).

#### POST /menus

**Request body:**

| Field | Type | Required | Rule |
|-------|------|----------|------|
| `key` | string | Yes | `^[a-z][a-z0-9-]*$` (e.g. `patient-detail`), max 100; unique; can never change |
| `label` | string | Yes | Not blank, max 255 |
| `path` | string | Yes | Not blank, max 512 |
| `type` | string | Yes | `NAV` or `DETAIL` |
| `parentId` | UUID | DETAIL only | NAV has no parent; DETAIL must have a NAV parent (no DETAIL under DETAIL) |
| `icon` | string | No | Max 100; blank is stored as no icon |
| `sortOrder` | int | Yes | Position in the sidebar, smaller first; the same number twice is allowed (ordered by `key`) |
| `isActive` | boolean | No | Missing = `true` |

| Status | Code | When |
|--------|------|------|
| 201 | — | Created; body = the menu (`children: []`); audit `MENU_CREATED` |
| 400 | `VALIDATION_ERROR` | Missing, blank or too long text; missing `type` or `sortOrder`; bad key format; DETAIL without parent; NAV with parent; unknown `parentId`; parent is a DETAIL |
| 409 | `DUPLICATE_MENU_KEY` | Key exists (also when two requests race: one 201, the others 409, never 500 — also when Keycloak answers the loser with an error instead of its own 409) |

#### PUT /menus/{id}

Change label, path, icon, sortOrder, isActive (and parent / type within the rules above).

The body is the **complete** new version of the menu, with the same fields and rules as `POST`, except:
`isActive` is required, and a left-out `icon` or `parentId` means none (there is no "keep the old
value"). Sending the same values as now → `200`, nothing written, no audit row.
The response is the edited menu itself, so `children` is always `[]`; read the tree with `GET /menus`.

Check order (first failure stops; nothing is written until all pass): shape checks → menu exists →
key unchanged → `isActive` present → `parentId` is not its own id → parent rules as on `POST` → a menu
with DETAIL menus under it does not become a DETAIL.

| Status | Code | When |
|--------|------|------|
| 200 | — | Updated; audit `MENU_UPDATED` with before/after. Same values as now: no audit |
| 400 | `VALIDATION_ERROR` | Different `key` (same key is fine); missing `isActive`; `parentId` = its own id; the `POST` parent rules; a NAV with children turned into DETAIL; any `POST` shape check |
| 404 | `MENU_NOT_FOUND` | Unknown id |

#### DELETE /menus/{id}

Deletes the menu; Keycloak also takes it out of every role that had it (B-44).

| Status | Code | When |
|--------|------|------|
| 204 | — | Deleted; audit `MENU_DELETED`, `before` = `{menu: {…}, roleIds: […]}` (the ids of the roles that had it, sorted) |
| 400 | `VALIDATION_ERROR` | A NAV that still has DETAIL children ("delete or move its DETAIL menus first"); nothing deleted |
| 404 | `MENU_NOT_FOUND` | Unknown id |

---

## 4. Request & Response Examples

All examples call the service directly on :8085 with a local token. Ids are examples.

```bash
TOKEN=$(./local/get-token.sh)          # superadmin, valid 5 minutes (developer-setup §9)
```

### 4.1 Load the sidebar

```bash
curl -s http://localhost:8085/admin/v1/me/menus -H "Authorization: Bearer $TOKEN"
```

SUPER_ADMIN has no menus (S2: the admin console's sidebar is fixed), so its answer is `{"data": []}`
— expected, not an error (D6). For a user whose roles have menus, see §3.2.

### 4.2 Create a role

```bash
curl -s -X POST http://localhost:8085/admin/v1/roles \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"name": "FACILITY_ADMIN", "displayName": "Facility admin", "description": "Runs one facility"}'
```

**201 Created.** The role has one permission row, `GET /admin/v1/me/**` (opens `/me` and `/me/menus`), and the realm role
`FACILITY_ADMIN` exists in Keycloak.

**Gateway not running** (normal locally without the gateway):

```json
{
  "error": {
    "code": "KEYCLOAK_SYNC_FAILED",
    "message": "Role created. Gateway not reachable at http://localhost:8095. Retry with POST /admin/v1/roles/a91f…/sync."
  }
}
```

The role is saved (`HTTP 502`); start the gateway and call `POST /roles/{id}/sync`.

### 4.3 Save a role's permissions

```bash
curl -s -X PUT http://localhost:8085/admin/v1/roles/a91f…/permissions \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"permissions": [
        {"httpMethod": "GET", "uriPattern": "/admin/v1/me/menus"},
        {"httpMethod": "GET", "uriPattern": "/admin/v1/users"}
      ]}'
```

**200 OK** when the sync succeeds, with the saved rows (new ids, in the order sent):

```json
{
  "data": [
    { "id": 51, "httpMethod": "GET", "uriPattern": "/admin/v1/me/menus", "description": null, "resourceCategory": null },
    { "id": 52, "httpMethod": "GET", "uriPattern": "/admin/v1/users", "description": null, "resourceCategory": null }
  ]
}
```

Leaving out the `/me/menus` row instead:

```json
{
  "error": {
    "code": "VALIDATION_ERROR",
    "message": "Every role must keep GET /admin/v1/me/menus, or its users cannot load their sidebar. Add it back to the list and save again. Nothing was changed."
  }
}
```

### 4.4 Create a user

```bash
curl -s -X POST http://localhost:8085/admin/v1/users \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"username": "alice", "email": "alice@example.org",
       "firstName": "Alice", "lastName": "Otieno",
       "roleIds": ["a91f…"]}'
```

**201 Created:**

```json
{
  "data": {
    "id": "7c3e…",
    "username": "alice",
    "email": "alice@example.org",
    "status": "ACTIVE",
    "roles": [{ "id": "a91f…", "name": "FACILITY_ADMIN", "displayName": "Facility admin" }]
  }
}
```

`roles` are sorted by name, each `{id, name, displayName}` as in `GET /users`. Alice gets no password; send her the
link with `POST /users/{id}/reset-password`.

**A step after Keycloak create failed, account removed again (`HTTP 502`):**

```json
{
  "error": {
    "code": "KEYCLOAK_SYNC_FAILED",
    "message": "User was not created. The Keycloak account was created but saving the user failed; it has been removed again. Nothing was changed. Try again."
  }
}
```

### 4.5 Give a role menus, with a warning

```bash
curl -s -X PUT http://localhost:8085/admin/v1/roles/a91f…/menus \
  -H "Authorization: Bearer $TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"menuIds": ["<dashboard id>", "<patient-detail id>"]}'
```

**200 OK**, saved, with `warnings: ["DETAIL 'patient-detail' given without its parent 'patients'; users get it only if another of their roles gives 'patients'."]` (§3.5).

---

## 5. Error Responses

### 5.1 Envelope

Every error, planned or not, has this body (B-03, D12):

```json
{ "error": { "code": "<CODE>", "message": "<text for a person>" } }
```

Spring's default error body (`timestamp`, `status`, `error`, `path`) never reaches a caller. No
exception text, SQL, stack trace, host or class name is ever put in `message`.

### 5.2 Error codes

| HTTP | Code | When | Source |
|------|------|------|--------|
| 400 | `VALIDATION_ERROR` | Body or query failed validation (incl. broken JSON, wrong field type), or a business rule (D4, D6, D9, S5, S10) | PRD App. B |
| 401 | `UNAUTHENTICATED` | Missing, invalid or expired token | PRD App. B |
| 403 | `FORBIDDEN` | Caller not a local user, or not ACTIVE | PRD App. B |
| 404 | `USER_NOT_FOUND` / `ROLE_NOT_FOUND` / `MENU_NOT_FOUND` | Unknown id | PRD App. B |
| 404 | `NOT_FOUND` | Unknown URL (e.g. `/admin/v1/rolez`) | D12 (new) |
| 405 | `METHOD_NOT_ALLOWED` | Wrong method for a URL | D12 (new) |
| 409 | `DUPLICATE_ROLE_NAME` | Role name taken (incl. by a gateway permission set, D11) | PRD App. B |
| 409 | `DUPLICATE_MENU_KEY` | Menu key taken | PRD App. B |
| 409 | `EMAIL_IN_USE` | Email taken (any case), or Keycloak already has the username/email | PRD App. B |
| 409 | `USERNAME_IN_USE` | Username taken | S8 (new) |
| 409 | `ROLE_IN_USE` | Deleting a role still held by a user | PRD App. B |
| 409 | `SYSTEM_ROLE_IMMUTABLE` | Changing or deleting a system role (incl. its menus and permissions) | PRD App. B |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | Body is not JSON (`Content-Type`) | D12 (new) |
| 500 | `INTERNAL_ERROR` | Anything unplanned (DB down, bug) | D12 (new) |
| 502 | `KEYCLOAK_SYNC_FAILED` | A Keycloak or gateway call failed — read `message` for what was saved | PRD App. B |

### 5.3 Fixed messages (400 / 401 / 403 / 409)

| Case | `message` |
|------|-----------|
| 401, any token problem | `Missing or invalid token.` — the actual reason is only in a DEBUG log |
| 403, genuine token but no `users` row | `Your account is not set up in the admin service. Ask an administrator to add you.` |
| 403, user INACTIVE or LOCKED | `Your account is not active. Ask an administrator to activate it.` |
| Bean validation (body or query) | `Invalid request: <field> <rule>.`, every failing field, A–Z, joined by `; ` — e.g. `Invalid request: name must not be blank.`, `Invalid request: pageSize must be less than or equal to 100.` |
| Value of the wrong type in the URL path or a query parameter (`/menus/abc`, `?page=abc`) | `Invalid request: id has an invalid value.`, `Invalid request: page has an invalid value.` |
| Broken JSON, missing body, wrong field type in the body | `Request body is not valid JSON, or a field has the wrong type.` |
| 404 `NOT_FOUND`, unknown URL | `No endpoint GET /admin/v1/rolez.` (method and path of the request) |
| 405 `METHOD_NOT_ALLOWED` | `Method DELETE is not allowed for this URL.` |
| 415 `UNSUPPORTED_MEDIA_TYPE` | `Content-Type text/plain is not supported. Send JSON (Content-Type: application/json).` (type/subtype only; no `Content-Type` counts as `application/octet-stream`) |
| Any other 4xx Spring raises itself (e.g. 406 when `Accept` asks for XML) | Keeps that status, code `VALIDATION_ERROR`: `The request could not be processed (HTTP 406).` No reference id, no ERROR log. With `Accept: application/xml` the body is empty, since only JSON can be sent |
| Empty permission list (D4) | `A role needs at least one permission: GET /admin/v1/me/menus, so its users can load their sidebar. Nothing was changed.` |
| A bad permission row | Bean validation, with the row's position — e.g. `Invalid request: permissions[1].httpMethod must be one of GET, POST, PUT, PATCH, DELETE; permissions[1].uriPattern must start with /.`, `Invalid request: permissions must not be null.`, `Invalid request: permissions[0] must not be null.` |
| Permissions without `/me/menus` (D6) | `Every role must keep GET /admin/v1/me/menus, or its users cannot load their sidebar. Add it back to the list and save again. Nothing was changed.` |
| Role rename (D9) | `Role name cannot be changed (it is used in Keycloak and the gateway). Only displayName and description can be edited. To use a different name, create a new role. Nothing was changed.` |
| Name used by a gateway permission set (D11, 409) | `This name is already used by an existing permission set in the gateway. Choose another name.` |
| Keycloak already has the account (S8 rule c, 409 `EMAIL_IN_USE`) | `Keycloak already has an account with this username or email that this service doesn't know. An operator must remove or link it.` |
| Keycloak refused a value of a new user (S8, 400 `VALIDATION_ERROR`) | `Keycloak refused the user: <field> <Keycloak error>. Nothing was created.` — e.g. `username error-invalid-length`; several fields joined by `; ` |
| Unknown user id (404 `USER_NOT_FOUND`) | `No user with id <id>.` |
| Different username in `PUT /users/{id}` (400) | `Username cannot be changed (it is the user's Keycloak login). Nothing was changed.` |
| Keycloak refused a profile change (S9, 400) | `Keycloak refused the change: <field> <Keycloak error>. Nothing was changed.` |
| Keycloak has the new email on an unknown account (S9, 409 `EMAIL_IN_USE`) | `Keycloak already has an account with this email that this service doesn't know. An operator must remove or link it. Nothing was changed.` |
| Unknown role ids in `POST /users` (400) | `Unknown role id(s): <id>, <id>. Nothing was created.` — each once, sorted as text |
| Email taken (409 `EMAIL_IN_USE`, `POST /users`) | `Email <email> is already used by another user.` |
| Username taken (409 `USERNAME_IN_USE`) | `Username <username> is already taken.` |
| Reset password for a non-ACTIVE user (S10 rule g) | `Activate the user first.` |
| Unknown role id (404 `ROLE_NOT_FOUND`) | `No role with id <id>.` |
| Role name taken (409 `DUPLICATE_ROLE_NAME`) | `A role named '<NAME>' already exists.` |
| System role changed or deleted (409 `SYSTEM_ROLE_IMMUTABLE`) | `'<NAME>' is a system role and can't be changed or deleted.` |
| Role still held by a user (409 `ROLE_IN_USE`) | `'<NAME>' is still held by at least one user (active or not). Remove it from those users first. Nothing was deleted.` |
| Unknown menu id (404 `MENU_NOT_FOUND`) | `No menu with id <id>.` |
| Unknown menu ids in `PUT /roles/{id}/menus` (400) | `Unknown menu id(s): <id>, <id>. Nothing was changed.` — each once, sorted as text |
| `menuIds` missing / a `null` in it | `Invalid request: menuIds must not be null.` / `Invalid request: menuIds[1] must not be null.` |
| Menu key taken (409 `DUPLICATE_MENU_KEY`) | `A menu with key '<key>' already exists.` |
| Menu key changed in `PUT` | `Menu key cannot be changed (consoles find their screens by it). To use a different key, create a new menu. Nothing was changed.` |
| Menu `isActive` missing in `PUT` | `Invalid request: isActive must not be null.` |
| Menu as its own parent | `A menu cannot be its own parent.` |
| NAV with a parent | `A NAV menu has no parent; leave parentId empty.` |
| DETAIL without a parent | `A DETAIL menu needs a NAV parent in parentId.` |
| Unknown parent | `parentId <id> is not a menu.` |
| Parent is a DETAIL | `The parent of a DETAIL menu must be a NAV menu; '<key>' is a DETAIL.` |
| `PUT` turning a menu with DETAIL menus into a DETAIL | `'<key>' has DETAIL menus under it, so it can't become a DETAIL. Move or delete them first. Nothing was changed.` |
| `DELETE` of a NAV with DETAIL menus | `'<key>' still has DETAIL menus under it. Delete or move its DETAIL menus first. Nothing was deleted.` |

Messages of other expected errors (other 404s and duplicates) are confirmed in the
sub-task that raises them. Expected errors never carry a reference id (D12 point 6).

### 5.4 502 `KEYCLOAK_SYNC_FAILED` messages

The message always says what **was** saved, so the caller knows what to retry.

**Gateway sync failed** (D3, S6, S10, S11). `<cause>` is one of:

| Gateway reply | `<cause>` |
|---------------|-----------|
| 206 + `failedRoles` | `Gateway reloaded its rules, but Keycloak role sync failed for: A, B.` |
| 401 | `Gateway did not accept this service's token (HTTP 401); see the gateway log.` |
| 403 | `Gateway refused the sync: this service's account lacks the gateway's sync role (HTTP 403).` |
| 404 | `Gateway has no sync endpoint (HTTP 404); permission sync may be off on the gateway.` |
| 500 (or other status) + `message` | `Gateway sync error: <gateway message>.` |
| Other status, no message | `Gateway sync error: HTTP <status>.` |
| Connection refused | `Gateway not reachable at <url>.` |
| No reply in 10s | `Gateway did not answer within 10s.` |
| No token from Keycloak (gateway not called) | `Could not get a token for the gateway from Keycloak: <reason>.` (§6.1) |

| Endpoint | `message` |
|----------|-----------|
| `POST /roles` | `Role created. <cause> Retry with POST /admin/v1/roles/<id>/sync.` (the real id) |
| `PUT /roles/{id}/permissions` | `Permissions saved. <cause> Retry with POST /admin/v1/roles/{id}/sync.` |
| `POST /roles/{id}/sync` | `Sync failed. <cause> Retry with POST /admin/v1/roles/{id}/sync.` |
| `DELETE /roles/{id}` | `Role deleted. Gateway sync failed: <reason> The gateway keeps the rules of <NAME> until the next successful sync of any role; no token carries the role any more.` |

**Keycloak call failed** (D8, S8, S9, S10):

| Case | `message` |
|------|-----------|
| Create user, Keycloak could not create the account | `User was not created. Keycloak could not create the account: <reason>. Nothing was changed. Try again.` |
| Create user, assigning the realm roles failed, undo worked | `User was not created. The Keycloak account was created but assigning its realm roles failed: <reason>; it has been removed again. Nothing was changed.` — e.g. `Keycloak has no realm role NURSE` |
| Create user, saving the user failed, undo worked | `User was not created. The Keycloak account was created but saving the user failed; it has been removed again. Nothing was changed. Try again.` (no database detail; that is in the ERROR log) |
| Create user, later step failed, undo failed | `User was not created. The Keycloak account <keycloakId> was created but could not be removed. An operator must delete it in Keycloak before retrying with the same username/email.` |
| Update profile, Keycloak failed | `Profile not changed. Keycloak error: <reason>. Nothing was changed.` |
| Update profile, commit failed after Keycloak | `Profile only partly applied: Keycloak has the new values, the user record does not. An operator must fix it.` |
| Status / roles, first Keycloak call failed | `<Status\|Roles> not changed. Keycloak error: <reason>. Nothing was changed.` |
| Status, half-done | `Status change only partly applied: Keycloak account <enabled\|disabled>, user record still <old status>. Keycloak and the user record now differ; an operator must fix it.` |
| Roles, half-done | `Role change only partly applied in Keycloak. Keycloak and the user record now differ; an operator must fix it.` |
| Reset password, Keycloak failed | `Password reset email not sent. Keycloak error: <reason>.` — e.g. `Failed to send execute actions email: Invalid sender address 'null'. …` when Keycloak has no mail settings |

Every half-done case also writes an ERROR log and a `*_FAILED` audit row.

### 5.5 Internal error (500)

```
HTTP/1.1 500 Internal Server Error
Content-Type: application/json

{
  "error": {
    "code": "INTERNAL_ERROR",
    "message": "Something went wrong on our side. The change in this request was not saved. Try again; if it keeps failing, report reference 7f3a9c2e."
  }
}
```

The same 8-character reference is on the ERROR log line with the full exception (D12):

```
ERROR [ref=7f3a9c2e] PUT /admin/v1/roles/r-2/permissions failed
      <full exception and stack trace>
```

"Was not saved" holds because each request's DB work is one transaction, and every step that
reaches Keycloak or the gateway is caught as a 502 instead.

### 5.6 403 from the gateway vs 403 from this service

| Who answers | Why | Body |
|-------------|-----|------|
| gateway-service | The caller's role has no `api_permissions` row for this method + URL | `{"error":"Forbidden","message":"Access denied: Insufficient permissions","status":403}` — `error` is **text** |
| cce-admin-service | Valid token, but the caller is not in `users` or not ACTIVE | `{"error":{"code":"FORBIDDEN","message":"Your account is not set up …"}}` or `…"Your account is not active …"` (§5.3) — `error` is an **object** with a `code` |

So a client tells them apart by the type of `error`. Checked against the real gateway in S13
(`S3RoleSetupE2E`, `S5DeactivateUserE2E`).

The gateway's other own answers, before a call reaches this service:

| Situation | Status | Body |
|-----------|--------|------|
| Token invalid or expired | 401 | `{"error":"Unauthorized","message":"Invalid or expired token","status":401}` |
| No `Authorization` header | **500** | `{"message":"Invalid Authorization header","status":500}` (the gateway's handling, not ours to change) |
| Path outside `/admin/**` (e.g. `/v3/api-docs`) | not forwarded | call this service on :8085 directly |

---

## 6. Downstream Calls (Outbound)

### 6.1 Gateway sync

```
POST {GATEWAY_BASE_URL}/api/permissions/sync-to-keycloak
```

- **`Authorization: Bearer <service token>`** (D16): this service's own `client_credentials` token,
  fetched fresh from Keycloak for every sync. The gateway needs `PERMISSION_SYNC_ENABLED=true` and
  the role `permission-sync` in the token.
- 10s to connect and 10s to answer; called **once**, never retried (Java's own HTTP client, which never
  resends a POST by itself).
- Global: the gateway reads all `api_permissions` rows, reloads its rules, then creates realm roles
  for every `permission_name` and deletes realm roles with no rows (D4).
- `GATEWAY_BASE_URL` local default `http://localhost:8095` (D3).

| Gateway reply | Reason (`GatewaySyncException` message) |
|---------------|--------|
| 200 + `success: true` | Success, no log |
| 206 + `failedRoles` | `Gateway reloaded its rules, but Keycloak role sync failed for: A, B.` (rules already reloaded) |
| 401 (token refused: `aud`, `iss`, expired, or the gateway can't reach Keycloak's keys) | `Gateway did not accept this service's token (HTTP 401); see the gateway log.` |
| 403 (token without the gateway's sync role) | `Gateway refused the sync: this service's account lacks the gateway's sync role (HTTP 403).` |
| 404 (the gateway's sync is switched off) | `Gateway has no sync endpoint (HTTP 404); permission sync may be off on the gateway.` |
| Any other reply with a `message` (e.g. 500, or 200 + `success: false`) | `Gateway sync error: <message>.` |
| Any other reply without one (e.g. a 200 that is not JSON) | `Gateway sync error: HTTP <status>.` |
| Connection refused | `Gateway not reachable at <GATEWAY_BASE_URL>.` |
| No reply in 10s | `Gateway did not answer within 10s.` |
| No token from Keycloak (gateway not called) | `Could not get a token for the gateway from Keycloak: <reason>.`, reason one of `Keycloak not reachable at <url>`, `Keycloak did not answer within 10s`, `Keycloak refused this service's client id or secret (HTTP 401)`, `HTTP <status>`, `HTTP 200 without an access token` |

Today's gateway sends 200 only with `success: true` (otherwise 206 or 500); a 200 that is not JSON
means something else answered, e.g. a wrong `GATEWAY_BASE_URL`.

Every failure → one WARN line, then 502 to the caller (§5.4), whose message starts with the
caller's own opening:

```
Gateway sync failed for role <id>: POST <url> → status=206, body=<full body>
Gateway sync failed for role <id>: POST <url> → status=none, body=none, error=could not connect
Gateway sync failed for role <id>: POST <url> → status=none, body=none, error=no answer within 10s
Gateway sync failed for role <id>: POST <url> → status=none, body=none, error=no token: <reason>
```

A `GatewaySyncException` that a caller does not turn into its own message still becomes 502
`KEYCLOAK_SYNC_FAILED` with the reason alone (`GlobalExceptionHandler`).

### 6.2 Keycloak Admin API

Through `KeycloakClient` (implemented on `keycloak-admin-client`), token from the
`client_credentials` grant of client `cce-admin-service`, realm `KEYCLOAK_REALM`, 10s timeout.
Each method is called at most once per request.

| Method | What it does in Keycloak | Sub-task | Used by |
|--------|--------------------------|----------|---------|
| `findUserByUsername(username)` | Exact-match username search (`GET /admin/realms/cce/users?username=…&exact=true`, tested in S0) | S2a | Bootstrap admin |
| `hasRealmRole(keycloakId, roleName)` | Checks effective realm roles (composite / group roles count) | S2a | Bootstrap admin |
| `createUser(…)` | Creates an enabled account with required action `UPDATE_PASSWORD`, no credentials. `POST …/users` → 201, id = last part of `Location`; 409 → `KeycloakConflictException`; 400 → `KeycloakRejectedException` with `<field> <errorMessage>` per field | S8 | `POST /users` |
| `assignRealmRoles(keycloakId, names)` | `GET …/users/{id}/role-mappings/realm/available`, picks the roles by name (a missing one → `Keycloak has no realm role <NAME>`, nothing given), then one `POST …/users/{id}/role-mappings/realm`. The service account may not read a role by name (403), but may list a user's available roles | S8 | `POST /users`, `PUT /users/{id}/roles` |
| `deleteUser(keycloakId)` | `DELETE …/users/{id}` → 204; 404 counts as deleted (create-user undo only) | S8 | `POST /users` |
| `updateUser(keycloakId, email, firstName, lastName)` | `PUT …/users/{id}` with only those three fields → 204; Keycloak keeps every other field. The library throws on an error status; the answer is read the same way as for create: 409 → `KeycloakConflictException`, 400 → `KeycloakRejectedException`, else (e.g. 404 `User not found`) → `KeycloakException` | S9 | `PUT /users/{id}` |
| `setEnabled(keycloakId, enabled)` | `PUT …/users/{id}` with only `{"enabled": …}` → 204; every other field kept. 404 → `User not found` | S10 | `PATCH /users/{id}/status` |
| `removeRealmRoles(keycloakId, names)` | `GET …/users/{id}/role-mappings/realm` (the roles held), picks the names, one `DELETE …/role-mappings/realm`; none held → no call | S10 | `PUT /users/{id}/roles` |
| `sendUpdatePasswordEmail(keycloakId)` | `PUT …/users/{id}/execute-actions-email` with `["UPDATE_PASSWORD"]` → 204; no mail server → 500 `Failed to send execute actions email: …` | S10 | `POST /users/{id}/reset-password` |

`…` = `{KEYCLOAK_BASE_URL}/admin/realms/{KEYCLOAK_REALM}`. JSON goes through the library's own
provider (`org.keycloak.admin.client.JacksonProvider`): it skips fields the 26.0 library doesn't know
when reading Keycloak 26.5's answers, and leaves empty fields out when writing — Keycloak 26.5 refuses
fields it doesn't know, even empty ones such as `verifiableCredentials` (found in S8's real run).
Keycloak's error text is read from `errorMessage`, else `error`. Every `KeycloakException` carries the
message (URL, step, reason) for logs and the bare reason (`getReason()`) for the caller's message.
`assignRealmRoles` also reads the roles held when a name is missing from "available", and skips the
ones the user already has (S10).

---

## 7. Not in v1

| Item | Why |
|------|-----|
| Audit-log read endpoint | PRD: not in CCE v2; operators query `audit_log` with SQL |
| Global permission catalog (`GET /permissions`) | PRD: permissions are viewed and edited per role only |
| `GET /menus/{id}` | Not in the PRD API table |
| Spring Boot Actuator endpoints (`/actuator/**`) | Not in the SPEC; health is `/admin/v1/health` |
| Facility-scope enforcement | PRD: `facilityScope` is stored and shown only |
