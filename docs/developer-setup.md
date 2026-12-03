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
│   └── FakeGateway.java          # Stand-in gateway for local demos (S6, §10.1)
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
    └── test/
        ├── java/org/openphc/cce/admin/…   # Tests (§13)
        └── resources/db/gateway-api-permissions-seed.sql  # Copy of the gateway's server seed (S2)
```

Planned additions (sub-task in brackets):

```
cce-admin-service/
└── local/
    ├── gateway.env.example                # Env vars for the local gateway, no secrets (S13)
    └── scenarios/
        ├── README.md                      # Start order and how to run the scripts (S13)
        └── s1.sh … s6.sh                  # End-to-end scenario scripts (S13)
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
| Client `cce-admin-service` | Confidential client with a service account. The service uses it to call the Keycloak Admin API. Secret from `.env`. Roles (in `realm-management`, realm `cce` only): `view-users`, `query-users`, `manage-users` |
| Client `cce-admin-local` | Public client for test tokens. Browser login only, redirect `http://localhost:9999/callback`. Adds `cce-admin-service` to the token's `aud`. Local only |
| Client `cce-admin-ui` | Public client for the admin console (`cce-admin-ui`) in the browser: Authorization Code + PKCE (S256), redirect and post-logout `http://localhost:3002/*`, web origin `http://localhost:3002`, no password grant. Adds `cce-admin-service` to the token's `aud`. Local only |
| Mail settings (`smtpServer`) | Emails go to Mailpit (`mailpit:1025`), from `noreply@cce.local` |

**Keycloak started before the admin console's client and mail settings were added:** run
`./local/setup-admin-ui.sh` once. It copies the `cce-admin-ui` client and the mail settings from
the realm file into the running realm and keeps every user and role. Safe to run again.

The realm file holds no people and no secrets: `superadmin` comes from the script below, and the
client secret is read from `.env` (`${KEYCLOAK_CLIENT_SECRET}`) during import.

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

### 10.2 Optional: the real gateway locally (S13)

To run the real sync and the real per-URL permission checks, run gateway-service **unchanged** on
:8095 with environment variables only (S13):

| Variable | Value |
|----------|-------|
| `SERVER_PORT` | `8095` |
| `DATABASE_URL` | R2DBC URL of Postgres on port 5434, database `admin_service` |
| `KEYCLOAK_SERVER_URL` | `http://localhost:8180` |
| `KEYCLOAK_TARGET_REALM` | `cce` |
| Keycloak master-realm admin login | From `.env` (`KEYCLOAK_ADMIN_USER` / `KEYCLOAK_ADMIN_PASSWORD`) |
| `JWT_ISSUER` | `http://localhost:8180/realms/cce` |
| `ADMIN_SERVICE_URI` | `http://localhost:8085` |

The variables come in `local/gateway.env.example` (no secrets); exact names, values and the run
command are confirmed in S13. Start order: §10 steps 1–3, then the gateway.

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
| `./gradlew bootJar` | Build the JAR only (no tests) |
| `./gradlew dependencies` | Show the dependency tree |

## 13. Testing

```bash
./gradlew build
```

| Kind | How | Sub-task |
|------|-----|----------|
| Service-layer tests | `KeycloakClient` and `GatewaySyncClient` mocked, so "Keycloak worked, DB failed" can be tested without a real Keycloak (PRD §9 "Testability") | S2a onwards |
| Migration tests | `MigrationTest` runs Flyway on a Testcontainers Postgres; `MigrationOverGatewayTableTest` loads the gateway's seed first, then migrates twice — **Docker must be running** | S2 |
| Gateway client test | `HttpGatewaySyncClientTest`: WireMock plays the gateway: 200 / 200 not JSON / 206 / 500 / 404 / refused / timeout | S6a |
| Audit assertion | `AuditAssert.exactlyOneRow(jdbc, action, entityId)`: every mutating endpoint has a test that asserts exactly one `audit_log` row (B-50) | S4 onwards |
| Error-handler / security tests | Test-only controllers under `src/test` | S1, S3 |
| End-to-end scenarios | `local/scenarios/s1.sh` … `s6.sh`: curl through the local gateway, PASS / FAIL per check | S13 |

Every acceptance criterion in SPEC §4 names the test that proves it.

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
| Reset password returns 502 locally | Mailpit is not running (`docker compose up -d`), or this Keycloak predates the mail settings: run `./local/setup-admin-ui.sh`. The email itself is at <http://localhost:8025> |
| Every call gets 401 `Missing or invalid token.` | No token, an expired one, one from another realm (`iss`), or one not meant for this service (`aud` without `cce-admin-service`). Get a fresh one with `get-token.sh`; the reason is in the DEBUG log of `JsonAuthEntryPoint` |
| `./gradlew build` fails in `MigrationTest` | Docker isn't running; Testcontainers needs it |
| `client version 1.32 is too old` in a migration test | Docker 29 needs Testcontainers 1.21.4 or newer, pinned in `build.gradle`. Keep the pin until Spring Boot brings a newer version |

---

Not covered in this guide: IDE setup, code-quality tooling (SonarQube / JaCoCo; not in v1), and
any server deployment (iteration 2).
