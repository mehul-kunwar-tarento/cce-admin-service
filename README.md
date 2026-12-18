# cce-admin-service

Backend for the CCE v2 Admin Module: users, roles, menus and API permissions. Menus, roles and
who holds which role are kept in Keycloak; users move there next (S17); Postgres keeps the API
permissions and the audit log.

- Design docs: [docs/README.md](docs/README.md)
- Full setup guide: [docs/developer-setup.md](docs/developer-setup.md)

## Local environment

Postgres (database `admin_service`, port 5434), Keycloak (realm `cce`, port 8180) and Mailpit
(catches emails, web page on port 8025) in Docker. Needs Docker with Compose, `curl` and `jq`.

### Start

```bash
cp .env.example .env              # first time only, then fill in the empty values
docker compose up -d              # check with: docker compose ps  (both "healthy")
./local/create-superadmin.sh      # first time, and after every reset
```

Keycloak already running from before the admin console's client and mail settings were added?
Run once (keeps all users and roles):

```bash
./local/setup-admin-ui.sh
```

### Stop

```bash
docker compose down               # local data is kept
```

### Reset (deletes all local data)

```bash
docker compose down -v
docker compose up -d
./local/create-superadmin.sh
```

### Get a token

```bash
TOKEN=$(./local/get-token.sh)     # superadmin, valid for 5 minutes
```

### Token values for the service (S3)

Read from a real token on 2026-11-12:

| Variable | Local value | Token claim |
|---|---|---|
| `JWT_ISSUER` | `http://localhost:8180/realms/cce` | `iss` |
| `JWT_AUDIENCE` | `cce-admin-service` | `aud` (`["cce-admin-service", "account"]`) |
| `JWT_ROLES_CLAIM_PATH` | `realm_access.roles` | holds `SUPER_ADMIN` |

### End-to-end run through the real gateway

With the service running (`SPRING_PROFILES_ACTIVE=local ./gradlew bootRun`) and
`../gateway-service` checked out:

```bash
./local/start-gateway.sh          # real gateway-service on :8095
./gradlew e2e                     # the PRD's six scenarios + the OpenAPI check
```

Details: [docs/developer-setup.md](docs/developer-setup.md) §10.2 and §13.
