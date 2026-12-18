# cce-admin-service — Design Docs

Backend for the CCE v2 Admin Module: users, roles, menus and API permissions. Menus, roles and
who holds which role are kept in Keycloak; users move there next (S17); Postgres keeps the API
permissions and the audit log.

## Documentation

Design docs, written before the code; each sub-task updates the parts it builds.

- [architecture-overview.md](architecture-overview.md) — system context, principles, package layout, error handling, security, deployment
- [api-reference.md](api-reference.md) — every endpoint, request/response, error codes and messages, outbound calls
- [data-dictionary.md](data-dictionary.md) — tables, seed data, request/response models, configuration, audit actions
- [flow-diagrams.md](flow-diagrams.md) — request, create-user, gateway-sync, role and bootstrap flows (Mermaid)
- [developer-setup.md](developer-setup.md) — local environment, running and testing the service

## How to read these docs

The docs refer to decisions, build steps and requirements by short codes. This section explains
them, so the docs can be read without SPEC.md. The SPEC holds the full reasoning and
evidence behind each one.

### Legend

| Code | Meaning | Where it is defined |
|------|---------|---------------------|
| `D<n>` | A design decision, e.g. D3 | SPEC §2 — summarised below |
| `S<n>` | A sub-task: one build step, one commit, e.g. S8 | SPEC §4 — listed below |
| `B-<n>` | A backend requirement in the PRD, e.g. B-31 | CCE v2 Admin Module PRD §7 |
| `F-<n>` | A frontend requirement in the PRD (admin UI, out of scope here) | PRD §8 |
| `Q<n>` | A question asked of the lead, not yet answered | SPEC §3 |
| `PRD §<n>`, `PRD App. B` | A section of the PRD; Appendix B is its error-code table | PRD |
| "(confirmed in S<n>)" | A value that only exists once that sub-task is built (a class name, a default, an exact message). The docs give the planned design; the sub-task fills in the real value | — |
| "Not in v1" | Deliberately not built in this version | — |
| Iteration 1 / 2 | 1 = built and shown locally (this design); 2 = deployed to dev | — |

### Decisions

| # | Status | Decision |
|---|--------|----------|
| D1 | Resolved | `api_permissions.id` is `BIGSERIAL` (a number), not UUID, because the gateway reads it as a number. The other 6 tables use UUID |
| D2 | Resolved | Our Flyway creates `api_permissions` only if it doesn't exist, in the shape the gateway and the server seed use, and never alters it |
| D3 | Resolved | Gateway sync: only `200` + `success:true` is success. Anything else (206, 500, other status, refused, no reply in 10s) → 502 `KEYCLOAK_SYNC_FAILED`; the DB change is kept and the message says what was saved; retry with `POST /admin/v1/roles/{id}/sync`. Local gateway: `http://localhost:8095` |
| D4 | Resolved | Every role always has at least one permission row. `POST /roles` adds `GET /admin/v1/me/**` (covers `/me` and `/me/menus`) and syncs; since S16 the service creates the role's realm role itself, before the row; an empty permission list is rejected (400) |
| D5 | Resolved | First admin: Flyway seeds the `SUPER_ADMIN` role and its `/admin/v1/**` rows; at startup the service finds the user named in `BOOTSTRAP_ADMIN_USERNAME` in Keycloak and links it. If that fails it logs an ERROR and keeps running |
| D6 | Resolved | Every role must keep a `GET` row matching `/admin/v1/me/menus`, or its users can't load their sidebar; saving permissions without it → 400. New roles get `GET /admin/v1/me/**`, which covers both `/me` and `/me/menus` |
| D7 | Resolved | `last_login_at` is taken from the token's `auth_time` by the security filter when it is newer; it never blocks a request and writes no audit row |
| D8 | Resolved | A change that succeeds in Keycloak but not in the DB (or the reverse) → 502, an ERROR log line and a `*_FAILED` audit row. Create user is undone once (the new Keycloak account is deleted); other cases are fixed by hand, with the DB as the source of truth |
| D9 | Resolved | A role's name can never change. `PUT /roles/{id}` with the same name is fine, a different name → 400; a system role → 409 first |
| D10 | Resolved | A role can be deleted only when no Keycloak user holds it (disabled users count). Its permission rows go in one transaction, and the service deletes its realm role (its menus go with it) just before the commit, then syncs; if the sync fails, the gateway keeps the role's rules until the next successful sync of any role |
| D11 | Resolved | `permission_name` = the role's name (a job role). Rows with other names, such as `COLLECTOR_EVENTS_WRITE`, are never read or changed; a new role can't take a name already used there (409) |
| D12 | Resolved | Every error is `{error:{code,message}}`. Four codes added to the PRD's list (`NOT_FOUND`, `METHOD_NOT_ALLOWED`, `UNSUPPORTED_MEDIA_TYPE`, `INTERNAL_ERROR`). A 500 carries a reference id that is also on the ERROR log line; internal details never reach the caller |
| D13 | **Open** (Q4) | Keycloak realm roles (PRD) or client roles (the deployed gateway)? Working default: realm roles. Must be answered before the dev deploy (iteration 2) |
| D14 | Resolved | Compared with Jay's data dictionary (PR #1) on 2026-11-19: our tables and the 12 menus (taken from `cce-insights-ui`) are kept; one index, `role_menus(menu_id)`, taken from his |
| D15 | Resolved | Keycloak is the store for users, roles and menus; Postgres keeps only `api_permissions` and `audit_log`. Menus are roles `menu:<key>` of client `cce-admin-service`, a role's menus are composites of its realm role, and entries this service manages carry `cceAdmin=true`. Keycloak is the source of truth; changes are written there first and audited after. Moved one piece per sub-task (S14–S19); the old tables go in S19 |

### Sub-tasks

Built in this order (PRD milestones in brackets). S0–S16 are built; S17–S19 are planned.

| # | Sub-task |
|---|----------|
| S0 | Local environment (M0) — done |
| S1 | Project skeleton, health, response envelope, errors (B1) |
| S2 | Flyway schema + seed (B1) |
| S3 | Security: JWT, roles claim, local ACTIVE user (B1) |
| S4 | Audit writer (B2) |
| S2a | Bootstrap admin on startup (B2) |
| S6a | Gateway sync client (B2) |
| S5 | Menus CRUD (B2) |
| S6 | Roles CRUD + guards (B2) |
| S7 | Role → menus (B2) |
| S8 | Keycloak client + create user (B3) |
| S9 | Users list / get / update (B3) |
| S10 | User status, roles, reset password (B3) |
| S11 | Role → permissions + gateway sync (B4) |
| S12 | Current user: `/me`, `/me/menus` (B5) |
| S13 | End-to-end run of the PRD scenarios through a local gateway (E2E) |
| S14 | Keycloak groundwork: user profile fields, service-account roles, Keycloak client calls, real Keycloak in tests (D15) — done |
| S15 | Menus and role → menus in Keycloak (D15) — done |
| S16 | Roles and user → roles in Keycloak (D15) — done |
| S17 | Users in Keycloak (D15) — planned |
| S18 | Security, `/me`, audit actor without our user table (D15) — planned |
| S19 | Drop the old tables (D15) — planned |
