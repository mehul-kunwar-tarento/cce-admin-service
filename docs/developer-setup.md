# cce-admin-service — Developer Setup

How to run the service and its local environment on your machine. The local environment (Postgres,
Keycloak, scripts) is built and tested (S0). Everything about the Java application is the planned
design; each part is marked with the sub-task that builds it and is confirmed there.

## 1. Prerequisites

| Tool | Version | Check |
|------|---------|-------|
| **Docker** | 24.x+ | `docker --version` |
| **Docker Compose** | 2.x (plugin) | `docker compose version` |
| **curl** | any | `curl --version` |
| **jq** | 1.6+ | `jq --version` |
| **Git** | 2.x+ | `git --version` |
| **Java** | 21 (from S1) | `java --version` → `21.x` |
| **Gradle** | nothing to install: the repo carries the wrapper `./gradlew`, which downloads Gradle 8.14.3 on first use (same as `gateway-service`) | `./gradlew --version` |

Ports used on your machine: **5434** (Postgres) and **8180** (Keycloak), bound to `127.0.0.1`
only. They avoid 5433 and 8080, used by `extras/cce-local-setup`.

From S1 on, the service itself uses **8085**. The stand-in gateway (S6) and the optional real local gateway (S13) use **8095**,
because 8090 is the local Protocol service.

## 2. Clone & Build

```bash
git clone https://github.com/mehul-kunwar-tarento/cce-admin-service.git
cd cce-admin-service
git switch demo-dev
```

From S1 on:

```bash
# Build with tests (from S2 on, Docker must be running: the migration test uses Testcontainers)
./gradlew build

# Build the JAR without running tests
./gradlew bootJar
```

## 3. Project Structure

```
cce-admin-service/
├── README.md                     # Quick start
├── LICENSE                       # Apache 2.0
├── docker-compose.yml            # Local Postgres + Keycloak
├── .env.example                  # Settings template (copy to .env)
├── .gitignore                    # Keeps .env out of git
├── local/
│   ├── keycloak/
│   │   └── cce-realm-local.json  # Realm "cce", imported when Keycloak starts
│   ├── create-superadmin.sh      # Creates the test user superadmin
│   ├── get-token.sh              # Prints a token for superadmin, or for another user: get-token.sh <user> <password>
│   ├── FakeGateway.java          # Stand-in gateway for local demos (S6, §10.1)
│   ├── start-gateway.sh          # Starts the real gateway-service on :8095 (S13, §10.2)
│   └── gateway.env.example       # The gateway's settings, no secrets; read by start-gateway.sh (S13)
├── docs/                         # This guide and the other design docs
├── build.gradle, settings.gradle          # Gradle build (S1)
├── gradlew, gradlew.bat, gradle/wrapper/  # Gradle wrapper, committed (S1)
└── src/
    ├── main/
    │   ├── java/org/openphc/cce/admin/…   # Layout: architecture-overview.md §6
    │   └── resources/
    │       ├── application.yml            # Environment-neutral defaults (S1)
    │       ├── application-local.yml      # Every localhost default (S1)
    │       └── db/migration/
    │           ├── V1__schema.sql         # pgcrypto + 7 tables (S2)
    │           └── V2__seed.sql           # 12 menus, SUPER_ADMIN, its 5 permission rows (S2)
    ├── test/
    │   ├── java/org/openphc/cce/admin/…   # Tests (§13)
    │   └── resources/db/gateway-api-permissions-seed.sql  # Copy of the gateway's server seed (S2)
    └── e2e/java/org/openphc/cce/admin/e2e/  # End-to-end scenarios against the running stack (S13, §13)
        ├── S1SidebarE2E.java … S6SyncFailureE2E.java   # The PRD's six scenarios
        ├── ApiDocsE2E.java                # /v3/api-docs lists the PRD's 24 endpoints
        └── support/                       # HTTP, SQL, Keycloak and gateway helpers
```

## 4. Gradle Build Configuration

Each dependency is added by the sub-task that first needs them. S1 rows are what `build.gradle`
has today; later rows are planned. Versions not written here come from the Spring Boot plugin.

| Dependency | Purpose | Added in |
|------------|---------|----------|
| `org.springframework.boot` 3.5.6 + `io.spring.dependency-management` 1.1.7, Java 21 toolchain | Base | S1 |
| `spring-boot-starter-web` | Spring Web MVC, embedded Tomcat | S1 |
| `spring-boot-starter-validation` | Bean validation on request bodies and query parameters | S1 |
| `spring-boot-starter-data-jpa` | JPA / Hibernate, Hikari connection pool | S1 |
| `org.postgresql:postgresql` (runtime) | Database driver | S1 |
| `org.springdoc:springdoc-openapi-starter-webmvc-ui` 2.8.13 | Swagger UI + `/v3/api-docs` | S1 |
| `spring-boot-starter-test` | JUnit 5, MockMvc, Mockito, AssertJ | S1 |
| `org.flywaydb:flyway-core` + `flyway-database-postgresql` (11.7.2) | Runs `db/migration` at startup; Postgres support is a separate module since Flyway 10 | S2 |
| `spring-boot-testcontainers`, `org.testcontainers:junit-jupiter` + `postgresql` (1.21.4) | Throwaway Postgres for the migration tests. Pinned to 1.21.4 (`ext['testcontainers.version']`): Spring Boot 3.5.6's 1.21.3 is rejected by Docker 29 | S2 |
| `spring-boot-starter-oauth2-resource-server` | JWT validation via JWKS: signature, `iss`, `aud`, `exp` | S3 |
| `org.keycloak:keycloak-admin-client` 26.0.13 | Keycloak Admin API (the 26.0 line is made for Keycloak 26 servers) | S2a |
| `org.wiremock:wiremock-standalone` 3.13.2 (test only) | Fake gateway in tests | S6a |
| Source set `e2e` + task `e2e` (`jackson-databind`, `postgresql` driver; test dependencies reused) | End-to-end scenarios in `src/e2e`. `./gradlew build` only compiles them; `./gradlew e2e` runs them against the running stack (§13) | S13 |


## 5. Settings (`.env`)

All passwords live in `.env`, which is in `.gitignore` and never committed.

```bash
cp .env.example .env
```

Fill in every empty value. Any random string works locally; to make one:

```bash
openssl rand -hex 16
```

| Variable | Used by | Meaning |
|---|---|---|
| `POSTGRES_DB` | Postgres | Database name, `admin_service` |
| `POSTGRES_USER` / `POSTGRES_PASSWORD` | Postgres | Database login |
| `KEYCLOAK_ADMIN_USER` / `KEYCLOAK_ADMIN_PASSWORD` | Keycloak | Admin console login (realm `master`) |
| `SUPERADMIN_PASSWORD` | `create-superadmin.sh`, `get-token.sh` | Password of the test user `superadmin` |
| `KEYCLOAK_CLIENT_SECRET` | Keycloak realm import | Secret of client `cce-admin-service` |

## 6. Application Configuration

From S1 on. Two files, one rule (B-13):

| File | Holds | Used |
|------|-------|------|
| `application.yml` | Only environment-neutral defaults: port 8085, timeouts, roles claim path | Always |
| `application-local.yml` | Every `localhost` value: DB URL and user, Keycloak URL, gateway URL `http://localhost:8095`, JWT issuer and audience | Only with `SPRING_PROFILES_ACTIVE=local` |

Without the `local` profile, a required variable with no value stops startup instead of silently
pointing at localhost. The full list of variables, defaults and local values is in
[Data Dictionary — §7](data-dictionary.md#7-configuration-properties).

Secrets are never in either file. Locally the service needs two of the `.env` values:

| Service variable | Local value | Sub-task |
|------------------|-------------|----------|
| `DB_PASSWORD` | `POSTGRES_PASSWORD` from `.env` | S1 |
| `KEYCLOAK_CLIENT_SECRET` | `KEYCLOAK_CLIENT_SECRET` from `.env` | S2a |

Nothing has to be exported by hand: with the `local` profile, `application-local.yml` reads `.env`
itself (`spring.config.import: optional:file:.env[.properties]`), and `DB_PASSWORD` falls back to
`POSTGRES_PASSWORD` from it. Run from the repo root, where `.env` is. On servers there is no `.env`
and no `local` profile: every value comes from an environment variable.

## 7. Docker Compose (Local Environment)

### What runs

| Container | Image | Port on your machine | Data kept in volume |
|---|---|---|---|
| `cce-admin-postgres` | `postgres:16` | `127.0.0.1:5434` | `postgres-data` |
| `cce-admin-keycloak` | `quay.io/keycloak/keycloak:26.5.4` (same as `deploy-scripts`) | `127.0.0.1:8180` | `keycloak-data` |
| `cce-admin-mailpit` | `axllent/mailpit:v1.34.1` | `127.0.0.1:8025` (web page) | none |

- Postgres holds only the service's database `admin_service`. Flyway creates the tables on the
  service's first start (S2).
- Keycloak runs in `start-dev` mode and keeps its own data in its built-in database
  (in the `keycloak-data` volume), not in Postgres.
- Mailpit catches every email Keycloak sends (password reset) and shows it at
  <http://localhost:8025>; nothing leaves the machine. Keycloak sends to it as host `mailpit`,
  port 1025, inside Docker's network.
- All three have health checks; `docker compose ps` shows `healthy` when they are ready
  (about 20 seconds).

### Commands

| What | Command | Local data |
|---|---|---|
| Start | `docker compose up -d` | kept |
| Status | `docker compose ps` | — |
| Logs | `docker compose logs -f keycloak` | — |
| Stop | `docker compose down` | kept |
| Reset | `docker compose down -v`, then start again and run `create-superadmin.sh` | **deleted** |

### Connect to the database

```bash
docker compose exec postgres psql -U admin_service -d admin_service
```

With `psql` installed on your machine: `psql -h localhost -p 5434 -U admin_service -d admin_service`
(password: `POSTGRES_PASSWORD` from `.env`).

## 8. Keycloak

Admin console: <http://localhost:8180> — log in with `KEYCLOAK_ADMIN_USER` /
`KEYCLOAK_ADMIN_PASSWORD`, then switch to realm **cce** (top-left).

### Realm `cce` (`local/keycloak/cce-realm-local.json`)

Imported automatically when Keycloak starts, **only if the realm does not exist yet**. After
changing this file, reset (`docker compose down -v`) for the change to take effect.

| Item | Purpose |
|---|---|
| Realm role `SUPER_ADMIN` | Role of the first admin (SPEC D5) |
| Realm role `permission-sync` | Lets this service call the gateway's sync (`PermissionSyncAuthFilter` asks for it). Held by our service account. The sync deletes realm roles that have no `api_permissions` row, so `V3__permission_sync_row.sql` gives it one (`POST /api/permissions/sync-to-keycloak`); it opens nothing, because the gateway checks rows only on its routes (SPEC D16) |
| Client `cce-admin-service` | Confidential client with a service account. The service uses it to call the Keycloak Admin API. Secret from `.env`. Roles (in `realm-management`, realm `cce` only): `view-users`, `query-users`, `manage-users` (users), `view-realm`, `manage-realm` (realm roles), `view-clients`, `manage-clients` (the menu roles on this client). Also the realm role `permission-sync`, and an audience mapper that adds `account` (the local gateway's `JWT_AUDIENCE`) to its tokens: without it they carry only `realm-management` and the gateway refuses them (401) |
| User profile (`components` → `UserProfileProvider`) | Keycloak's 4 default fields unchanged, plus `cceAdmin` (`true`), `status` (`ACTIVE` / `INACTIVE` / `LOCKED`), `facilityScope`, `lastLoginAt`. Ours are seen and edited by admins only, so a user can't change their own status in the account page. Keycloak 26 drops attributes the profile doesn't declare. Stored as one escaped JSON string under `kc.user.profile.config` (Keycloak's format); to edit it, change it in the admin console (Realm settings → User profile → JSON editor) and paste it back as a string |
| Client `cce-admin-local` | Public client for test tokens. Browser login only, redirect `http://localhost:9999/callback`. Adds `cce-admin-service` to the token's `aud`. Local only |
| Client `cce-admin-ui` | Public client for the admin console (`cce-admin-ui`) in the browser: Authorization Code + PKCE (S256), redirect and post-logout `http://localhost:3002/*`, web origin `http://localhost:3002`, no password grant. Adds `cce-admin-service` to the token's `aud`. Local only |
| Mail settings (`smtpServer`) | Emails go to Mailpit (`mailpit:1025`), from `noreply@cce.local` |

**`manage-clients` is broad:** it lets the service change any client of realm `cce`, secrets
included, not only its own menu roles. Keycloak's fine-grained admin permissions could limit it to
one client, at the cost of much more setup; not done for now.

**Keycloak started before the admin console's client and mail settings were added:** run
`./local/setup-admin-ui.sh` once. It copies the `cce-admin-ui` client and the mail settings from
the realm file into the running realm and keeps every user and role. Safe to run again.

The realm file holds no people and no secrets: `superadmin` comes from the script below, and the
client secret is read from `.env` (`${KEYCLOAK_CLIENT_SECRET}`) during import.

### On servers

This service calls the gateway's sync with its own token (SPEC D16). Wherever it runs behind the
gateway, the server needs (none of it is in this repo; deploy-scripts doesn't hold this service yet):

| # | What | Why |
|---|---|---|
| a | Gateway `PERMISSION_SYNC_ENABLED=true` (deploy-scripts sets `false` today) | Without it the sync endpoint doesn't exist: every role change → 502 "has no sync endpoint", and the gateway reloads its rules only on restart |
| b | The gateway's own Keycloak service-account client for the sync (`KEYCLOAK_ADMIN_CLIENT_ID` / `KEYCLOAK_ADMIN_CLIENT_SECRET`) | Servers removed the gateway's admin user; the sync's Keycloak step needs a login |
| c | Our service account holds the sync role where the gateway reads roles: there a **client role** `permission-sync` of `gateway-service` (`JWT_ROLES_CLAIM_PATH=resource_access.gateway-service.roles`) | Otherwise 403 "lacks the gateway's sync role". The sync never deletes client roles, so no keep-alive row is needed there |
| d | Our token's `aud` contains `gateway-service` (the `gateway-audience` scope on client `cce-admin-service`) | The gateway checks `aud` against its `JWT_AUDIENCE`: otherwise 401 |
| e | `KEYCLOAK_BASE_URL` = the public Keycloak URL (`https://<INGRESS_HOST>/auth`), with the gateway's hostAlias (`INGRESS_HOST` → Traefik) on this service's pod | Keycloak there writes `iss` from the URL it was asked at, and the gateway wants the public issuer: otherwise 401. `JWT_ISSUER` needs the hostAlias anyway |

### Test user `superadmin`

```bash
./local/create-superadmin.sh
```

Creates `superadmin` (email `superadmin@cce.local`, name Super Admin), sets its password from
`SUPERADMIN_PASSWORD` and gives it realm role `SUPER_ADMIN`. Safe to run again: an existing
user is not created twice. Run it after every reset.

On other environments a person does this by hand in the Keycloak admin console (SPEC D5).

## 9. Getting a Token

```bash
TOKEN=$(./local/get-token.sh)
```

The script logs in the way a browser does (login page → code → token), because only that kind of
login puts `auth_time` in the token (see Troubleshooting). The token is valid for 5 minutes.

For another user, e.g. to show that a deactivated user's token gets 403:
`./local/get-token.sh alice '<password>'`. Users made by `POST /users` have no password, so for a
local demo set one by hand in Keycloak's admin console (Users → alice → Credentials → Set password,
Temporary off) and remove the pending "Update Password" action. Never through the admin service.
The end-to-end scenarios (§13) do the same for the users they create, through Keycloak's Admin API
(`support/Keycloak.setPassword`); local only.

To read what is inside:

```bash
./local/get-token.sh | jq -R 'split(".") | .[1] | gsub("-";"+") | gsub("_";"/") | @base64d | fromjson'
```

Claims to expect:

| Claim | Local value |
|---|---|
| `iss` | `http://localhost:8180/realms/cce` |
| `aud` | `["cce-admin-service", "account"]` |
| `realm_access.roles` | contains `SUPER_ADMIN` |
| `auth_time` | time of login (seconds since 1970, UTC) |
| `sub` | `superadmin`'s Keycloak id (new after every reset) |

## 10. Running the Application

From S1 on.

**Start order:**

```bash
docker compose up -d                              # 1. Postgres + Keycloak (§7)
./local/create-superadmin.sh                      # 2. first time, and after every reset (§8)
SPRING_PROFILES_ACTIVE=local ./gradlew bootRun     # 3. the service on :8085 (S1)
```

What happens at startup:

1. Flyway runs `V1__schema.sql` and `V2__seed.sql` on a fresh database (S2).
2. `BootstrapAdminRunner` looks up `BOOTSTRAP_ADMIN_USERNAME` (locally `superadmin`) in Keycloak
   and links it as the first local SUPER_ADMIN (S2a). If it can't, it logs an ERROR and the
   service keeps running.
3. `MenuSeedRunner` creates in Keycloak the default menus it doesn't have yet, as roles
   `menu:<key>` of client `cce-admin-service` (S15), and logs `menus seeded: created N, already there M`.
   Menus already there are never changed. If Keycloak is down it logs an ERROR, keeps running, and
   tries again on the next start. Turned off by `cce.keycloak.seed-keycloak: false` (only the tests do).

Until `superadmin` is linked, its valid token gets 403 `FORBIDDEN` — the service only accepts
local ACTIVE users (B-12).

### 10.1 Stand-in gateway (local demos)

Without a gateway the service works, but every call that ends in a gateway sync (create / delete a
role, save permissions, `/sync`) returns 502 `Gateway not reachable at http://localhost:8095` while
keeping the DB change. That is expected.

For a local demo, run the stand-in in its own terminal (Java 21 runs the single file directly):

```bash
java local/FakeGateway.java
# Stand-in gateway on http://localhost:8095/api/permissions/sync-to-keycloak (Ctrl+C to stop)
# 11:42:07  sync called → 200 success        ← one line per sync from the service
```

It answers every `POST /api/permissions/sync-to-keycloak` with `200 {"success": true, …}`, so creating
and deleting roles answer 201 / 204. It **syncs nothing**: Keycloak gets no realm roles from it, so a
user can't be created with a role made this way (S8); that needs the real gateway (§10.2). It is
never used on a server, where `GATEWAY_BASE_URL` points at the real gateway.

### 10.2 The real gateway locally (S13)

To run the real sync and the real per-URL permission checks, run gateway-service **unchanged** on
:8095. It needs a checkout next to this repo (`../gateway-service`, or set `GATEWAY_DIR`) and only
environment variables:

```bash
# §10 steps 1–3 first; stop the stand-in (§10.1) if it runs: ss -ltnp 'sport = :8095' → kill <pid>
./local/start-gateway.sh
# Starting gateway-service on :8095 (log: build/gateway.log) …
# Gateway up on http://localhost:8095 after 15s
```

The script reads `.env`, then `local/gateway.env.example` (no secrets: its `${…}` take the passwords
from `.env`), refuses when something already listens on :8095, starts the gateway in the background
and waits until `/actuator/health` answers. Stop it by its port: `ss -ltnp 'sport = :8095'`, then
`kill <pid>`.

| Variable | Local value |
|----------|-------------|
| `SERVER_PORT` | `8095` (8090 is the local Protocol service) |
| `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD` | `r2dbc:postgresql://localhost:5434/admin_service`, user and password from `.env` |
| `KEYCLOAK_SERVER_URL`, `KEYCLOAK_REALM`, `KEYCLOAK_TARGET_REALM` | `http://localhost:8180`, `master`, `cce` |
| `KEYCLOAK_ADMIN_USERNAME`, `KEYCLOAK_ADMIN_PASSWORD` | `KEYCLOAK_ADMIN_USER` / `KEYCLOAK_ADMIN_PASSWORD` from `.env` |
| `PERMISSION_SYNC_ENABLED`, `PERMISSION_SYNC_REQUIRED_ROLE` | `true`, `permission-sync` (the sync endpoint is off by default; our service account holds the role) |
| `JWT_ISSUER`, `JWT_AUDIENCE`, `JWT_ROLES_CLAIM_PATH` | `http://localhost:8180/realms/cce`, `account`, `realm_access.roles` |
| `ADMIN_SERVICE_URI` | `http://localhost:8085` |
| `ALLOWED_ORIGINS` | `http://localhost:3000,http://localhost:3002` (the admin console's address must be listed, or its POST / PUT / DELETE get an empty 403) |

What to know about it:

- It forwards only `/admin/**`, each call after its own token and rule check. `/admin/v1/health`
  through it needs a token (it treats only `/health`, `/actuator`, … as public); Swagger
  (`/v3/api-docs`, `/swagger-ui.html`) is not forwarded: use :8085 for those.
- It keeps its rules (`api_permissions`) in memory: loaded at start and again on every sync.
- **Every sync deletes the realm roles of realm `cce` that have no `api_permissions` row** (except
  `default-roles-*`, `offline_*`, `uma_*`). Don't create realm roles by hand while using it; before
  its first sync, compare the realm roles with `SELECT DISTINCT permission_name FROM api_permissions`.
  `permission-sync` survives through its `V3` row.
- Its sync endpoint (`/api/permissions/**`) wants a Bearer token with the role `permission-sync`. This
  service sends its own, fetched fresh from Keycloak for every sync (`ServiceTokenClient`).
- Its own answers differ from ours: see api-reference §5.6.
- The stand-in answers `/actuator/health` with 404, the real one with 200: that is how the
  end-to-end scenarios tell them apart (§13).

## 11. Verifying the Setup

Local environment (S0):

```bash
docker compose ps                                                     # both "healthy"
curl -s -o /dev/null -w '%{http_code}\n' http://localhost:8180/realms/cce   # 200
./local/get-token.sh > /dev/null && echo "token OK"
```

Service (planned; sub-task in brackets):

```bash
curl -s http://localhost:8085/admin/v1/health | jq                    # {"status":"UP","db":"UP"} (S1)
curl -s -o /dev/null -w '%{http_code}\n' http://localhost:8085/swagger-ui.html   # 302 to /swagger-ui/index.html (S1)
# App log on the first start: INFO … bootstrap admin superadmin linked (S2a)

TOKEN=$(./local/get-token.sh)
curl -s http://localhost:8085/admin/v1/me -H "Authorization: Bearer $TOKEN" | jq
# 200 with username "superadmin", roles ["SUPER_ADMIN"] (needs S2a + S12)
```

In Swagger UI (`http://localhost:8085/swagger-ui/index.html`): **Authorize** → paste the output of
`./local/get-token.sh` → Authorize → Close. Every "Try it out" then sends the token; it lasts 5
minutes, then repeat (S2a).

## 12. Useful Gradle Commands

| Command | Purpose |
|---------|---------|
| `./gradlew build` | Full build + all tests (what "done" requires, PRD §11) |
| `./gradlew test` | Tests only |
| `./gradlew test --tests MigrationTest` | One test class |
| `SPRING_PROFILES_ACTIVE=local ./gradlew bootRun` | Run the service locally |
| `./gradlew e2e` | End-to-end scenarios against the running stack (§13); one: `./gradlew e2e --tests '*S3*'` |
| `./gradlew bootJar` | Build the JAR only (no tests) |
| `./gradlew dependencies` | Show the dependency tree |

## 13. Testing

```bash
./gradlew build
```

| Kind | How | Sub-task |
|------|-----|----------|
| Service-layer tests | `KeycloakClient` and `GatewaySyncClient` mocked, so "Keycloak worked, DB failed" can be tested without a real Keycloak (PRD §9 "Testability"); user and role tests still work this way | S2a onwards |
| Migration tests | `MigrationTest` runs Flyway on a Testcontainers Postgres; `MigrationOverGatewayTableTest` loads the gateway's seed first, then migrates twice — **Docker must be running** | S2 |
| Gateway client test | `HttpGatewaySyncClientTest`: WireMock plays the gateway: 200 / 200 not JSON / 206 / 500 / 404 / refused / timeout | S6a |
| Audit assertion | `AuditAssert.exactlyOneRow(jdbc, action, entityId)`: every mutating endpoint has a test that asserts exactly one `audit_log` row (B-50) | S4 onwards |
| Error-handler / security tests | Test-only controllers under `src/test` | S1, S3 |
| Keycloak-backed tests | A real Keycloak 26.5.4 in Docker (`support/KeycloakTestContainer`), loaded with `local/keycloak/cce-realm-local.json`, started once and shared by every test class (about 15 s). Used by the `KeycloakClient*Test` classes, the user-profile test, the menu seed, and the menu, role-menu and `/me` controller tests. Keycloak can't roll back, so those tests don't use `@Transactional`: each starts by clearing the tables it reads and calling `KeycloakMenus.resetToDefaults` — **Docker must be running** | S14, S15 |
| Addresses never called | Tests that need a Keycloak or gateway address they don't call use `http://127.0.0.1:1` / `:2` (refused at once), never a made-up host name: some networks' DNS answers any name. The startup menu seed is off in Spring tests (`src/test/resources/config/application.properties`) | S15 |
| End-to-end scenarios | `src/e2e`, run with `./gradlew e2e` (below) | S13 |

Every acceptance criterion in SPEC §4 names the test that proves it.

### End-to-end scenarios (`./gradlew e2e`)

The PRD's six scenarios, plus the OpenAPI check, against the **running** stack: nothing is mocked.
Each scenario is one JUnit class; each step is one method, run in order; it creates its own roles
and users with new names on every run (they stay in the local data).

```bash
docker compose up -d                                  # 1. Postgres, Keycloak, Mailpit
SPRING_PROFILES_ACTIVE=local ./gradlew bootRun        # 2. the service (own terminal)
./local/start-gateway.sh                              # 3. the real gateway (§10.2)
./gradlew e2e                                         # 4. all scenarios
```

| Class | Scenario | Checks |
|---|---|---|
| `S1SidebarE2E` | Console user logs in | Menu ids from `GET /menus`; `/me` and `/me/menus` through the gateway; exactly the role's 2 menus |
| `S2CreateUserE2E` | Onboard a user with 2 roles | 201; Keycloak account with both realm roles; `users` row, 1 `USER_CREATED` (role links only in Keycloak since S16) |
| `S3RoleSetupE2E` | Create and set up a role | realm role straight away, marked `cceAdmin=true`, id = the role's id; its 2 menus as composites; permissions; the role's user gets 200 on `GET /users`, the **gateway's** 403 on `POST /roles` and on `GET /users/{id}` |
| `S4ChangeUserRolesE2E` | Change a user's roles | `[A, B]` → `[B, C]`: Keycloak = `[B, C]`; 1 `USER_ROLES_UPDATED` |
| `S5DeactivateUserE2E` | Deactivate a user | Keycloak disabled; INACTIVE, realm role kept in Keycloak; old token → **our** 403; new login refused by Keycloak |
| `S6SyncFailureE2E` | Sync fails, then Re-sync | **Stops the gateway**, saves straight on :8085 → 502: realm role made and marked, default row and later rows kept; starts it; `/sync` → 204 and the gateway writes the realm role's description; a second `/sync` → 204 and `permission-sync` is still held by our service account. Always leaves the gateway running |
| `ApiDocsE2E` | B-06 | `/v3/api-docs` lists exactly the PRD's 24 endpoints |

Each class first checks that the **real** gateway is on :8095 (not the stand-in). Users made by
`POST /users` get a password through Keycloak's Admin API and log in browser-style, so their
tokens have `auth_time` like real ones.

## 14. Troubleshooting

| Problem | Cause and fix |
|---|---|
| `port is already allocated` on `up` | Another program uses 5434 or 8180. Find it with `ss -ltnp \| grep -E ':(5434\|8180) '` |
| `set POSTGRES_PASSWORD in .env` (or another variable) on `up` | `.env` is missing or has an empty value. See §5 |
| Keycloak stays `starting` / `unhealthy` | `docker compose logs keycloak`. It needs about 20 seconds; the health check gives it up to 2 minutes |
| Changed `cce-realm-local.json`, nothing changed in Keycloak | The realm is imported only when it does not exist. Reset: `docker compose down -v && docker compose up -d`, then `./local/create-superadmin.sh` |
| `get-token.sh`: `login failed for superadmin` | User missing (e.g. after a reset) or wrong password. Run `./local/create-superadmin.sh` |
| Token has no `auth_time` | It came from a password-grant login. In Keycloak 26.5.4 only a browser-style login sets `auth_time`. Use `get-token.sh` |
| `create-superadmin.sh` prints `Logging into …` and `Created new user with id …` | Info lines from Keycloak's `kcadm` tool, not errors |
| Service won't start, error names `DB_URL`, `JWT_ISSUER` or `JWT_AUDIENCE` | Started without the `local` profile. Use `SPRING_PROFILES_ACTIVE=local` |
| `superadmin`'s token gets 403 `FORBIDDEN` (planned, S2a / S3) | Not linked yet. Check the startup log for the bootstrap ERROR (`create superadmin in Keycloak first`, missing `SUPER_ADMIN` role, no email) and that `BOOTSTRAP_ADMIN_USERNAME` is set; fix, then restart the service. After a Keycloak reset, `superadmin` has a new id — reset the DB too |
| Creating or deleting a role, or saving permissions, returns 502 `Gateway not reachable at http://localhost:8095` | No gateway on 8095. The DB change is saved. Start the stand-in (§10.1) or the real gateway (§10.2); then, for a role that exists, call `POST /admin/v1/roles/{id}/sync` (S11) |
| `/menus` empty, or `menus seeded` missing from the startup log | Keycloak was down at startup (look for `Default menus not seeded`): start it, then restart the service. Or Keycloak still has the realm from before S14: its service account can't create roles. Reset as for a changed realm file (above) |
| `/menus`, `/roles/{id}/menus` or `/me/menus` return 502 `Keycloak error: …` | Keycloak can't be reached, or (`HTTP 403` in the reason) the realm predates S14's service-account roles: reset it |
| Role change returns 502 `… Gateway did not accept this service's token (HTTP 401) …` | The gateway's log says why (`Error validating token`): our token's `aud` lacks the gateway's `JWT_AUDIENCE`, its `iss` isn't the gateway's `JWT_ISSUER`, or the gateway can't reach Keycloak's keys. Locally: Keycloak still has the realm from before S16a (no audience mapper): reset it as for a changed realm file |
| Role change returns 502 `… lacks the gateway's sync role (HTTP 403) …` | Our service account doesn't hold the role in `PERMISSION_SYNC_REQUIRED_ROLE` (`permission-sync`). Locally: the realm predates S16a (reset it), or the role was deleted by hand: the next sync re-creates the role from its `V3` row but not the assignment; give it back to `service-account-cce-admin-service` in the admin console |
| Role change returns 502 `… has no sync endpoint (HTTP 404) …` | The gateway runs without `PERMISSION_SYNC_ENABLED=true` (`local/gateway.env.example` sets it; restart the gateway after changing it) |
| Role change returns 502 `… Could not get a token for the gateway from Keycloak: …` | Keycloak is down, or `KEYCLOAK_CLIENT_SECRET` doesn't match the client's secret. Nothing was sent to the gateway |
| Reset password returns 502 locally | Mailpit is not running (`docker compose up -d`), or this Keycloak predates the mail settings: run `./local/setup-admin-ui.sh`. The email itself is at <http://localhost:8025> |
| Every call gets 401 `Missing or invalid token.` | No token, an expired one, one from another realm (`iss`), or one not meant for this service (`aud` without `cce-admin-service`). Get a fresh one with `get-token.sh`; the reason is in the DEBUG log of `JsonAuthEntryPoint` |
| `start-gateway.sh`: `something already listens on :8095` | The stand-in or a gateway is running. `ss -ltnp 'sport = :8095'` → `kill <pid>`, then start again |
| `./gradlew e2e`: `… is not the real gateway (/actuator/health → 404)` | The stand-in is on :8095. Stop it by its port, then `./local/start-gateway.sh` |
| A call through :8095 without a token gets **500** `Invalid Authorization header` | The gateway's own answer when the header is missing (api-reference §5.6); add `Authorization: Bearer <token>` |
| `./gradlew build` fails in `MigrationTest` | Docker isn't running; Testcontainers needs it |
| `client version 1.32 is too old` in a migration test | Docker 29 needs Testcontainers 1.21.4 or newer, pinned in `build.gradle`. Keep the pin until Spring Boot brings a newer version |

---

Not covered in this guide: IDE setup, code-quality tooling (SonarQube / JaCoCo; not in v1), and
any server deployment (iteration 2).
