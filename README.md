# Cruise Portal

Cruise Portal provides passenger services and selected crew operations for one cruise ship across multiple voyages.
Phase 1 uses fictional data only.

Passengers can sign in, view the dining sessions of today and the next two days, reserve seats for themselves and their booking group, transfer reservation management, change or cancel reservations, see their itinerary and managed reservations, view their own voyage summary, and sign out.
Staff can manage accounts, temporary passwords, roles, venue access, restaurants, and dining sessions, including repeat and copy operations.
Staff authentication and protected audit access are available.
PostgreSQL stores application data with Flyway migrations.
Planned Phase 1 features include activity reservations, dining menus and attendance, notifications, and manual payment records.

The stack uses two React/TypeScript applications, one Spring Boot modular monolith, and PostgreSQL.
See the [PRD](docs/PRD_v1.2.md) for requirements and the [TDD](docs/TDD_v0.17.md) for technical design.

## Run locally

### Prerequisites

- Docker Desktop with Docker Compose v2, running before you start.
- A terminal in the repository root.
- Internet access for initial image and dependency downloads.
- Python 3 for local identity-key setup.

Java, Maven, and Node run in containers. You do not need to install them on the host.

### First-time setup

1. Copy the local configuration template:

   ```sh
   cp -n .env.example .env
   ```

2. Set your own `POSTGRES_USER`, `POSTGRES_PASSWORD`, `MENU_STORAGE_ACCESS_KEY`, and `MENU_STORAGE_SECRET_KEY` in `.env`. Do not use production credentials.
3. Set `LOCAL_UID` and `LOCAL_GID` in `.env` to the results of `id -u` and `id -g`.
4. Set `STAFF_IDENTITY_ZONE` to the ship's IANA timezone. This local demonstration uses `Asia/Kuala_Lumpur`.
5. Create the two local identity keys and the passenger PIN lookup key:

   ```sh
   bash tests/local/prepare-staff-secrets.sh
   bash tests/local/prepare-passenger-secret.sh
   ```

6. Generate development TLS material once:

   ```sh
   bash tests/local/prepare-staff-tls.sh
   ```

Git ignores `.env` and `.local/`. Never commit credentials, certificates, or private keys from these locations.
Identity keys and the PIN lookup key remain in `.local/secrets/`, mounted read-only into the backend. Retain all three keys with encrypted database backups.
A replacement PIN lookup key cannot match existing passenger PINs.
Existing key files remain unchanged. Restore original keys if files are missing. Replacement keys cannot read existing identity data.
The TLS script refuses to overwrite existing keys. Do not repeat it for normal application starts.
Exception: a certificate made before F-09 has no `passenger.localhost` host name. The script then reissues only the server certificate. The CA stays unchanged.
For warning-free browsing, configure browser trust for `.local/tls/ca.crt` yourself. The scripts do not change system trust stores.

### Start and open the application

```sh
docker compose up --build -d
```

| Service | URL | Expected result |
|---|---|---|
| Passenger portal | <https://passenger.localhost:5173> | Passenger sign-in form |
| Staff portal | <https://localhost:5174> | Staff sign-in form |
| Local Swagger UI (staff) | <https://localhost:5174/docs/> | Interactive staff API documentation |
| Local Swagger UI (passenger) | <https://passenger.localhost:5173/docs/> | Interactive passenger API documentation |
| Backend health | <https://passenger.localhost:5173/api/v1/health> | Status `UP` |

Ports bind only to the local computer. PostgreSQL has no published host port.
The passenger portal uses the host name `passenger.localhost`, which also points to the local computer. Browsers keep saved passwords per host name. A separate name stops the browser from offering a staff login saved for `localhost` in the passenger PIN field.
Swagger UI uses the current browser session and supplies CSRF tokens automatically.
The raw API descriptions are `/api/v1/staff/openapi` and `/api/v1/passenger/openapi`.

### Load optional demo data

The database starts with empty application tables. Neither loader runs automatically at startup.

#### Staff accounts

```sh
docker compose build staff-loader
bash tests/local/load-staff-data.sh
```

The loader privately prompts for two passwords you supply and prints the generated Staff IDs.
It creates a designated administrator and an ordinary staff account with fictional identities.
The administrator can read audit events and manage accounts, roles, venue assignments, and restaurants.
The loader adds two fictional restaurants and two fictional activity venues.
The ordinary staff account can manage sessions and view their reservations at Fictional Coral Dining.
It stores password hashes and encrypted identities, and refuses a nonempty staff dataset.
Use a printed Staff ID and its supplied password to sign in.
To keep the printed Staff IDs for later, save them in `.local/demo-credentials.md`.

For existing demo accounts, build the current `staff-loader` and run this explicit update with their original Staff IDs:

```sh
bash tests/local/complete-staff-data.sh AUDIT_READER_STAFF_ID ORDINARY_STAFF_ID
```

The command adds missing fictional identities and demo venues.
It grants account, role, venue assignment, and restaurant management to the selected audit reader.
It preserves Staff IDs, credentials, existing permissions, and history. Repeating it does not replace completed identities.
It does not run at application startup or through production migrations.

The account administrator can create accounts, update identity details, view protected history, disable/reactivate accounts, and issue temporary passwords.
The system generates every temporary password and shows it one time with a Copy action. Administrators cannot choose one.
New accounts stay pending until staff change their temporary password. Temporary passwords expire after 24 hours.
Disabling or issuing a recovery password ends existing sessions. Administrators cannot disable or reset their own accounts.
The interface provides no Archive or Delete action.

If no other administrator can reset an administrator's password, run this explicit local command with that Staff ID:

```sh
bash tests/local/reset-staff-password.sh STAFF_ID
```

The command prints a generated temporary password once. It replaces the credential, ends the account's sessions, and keeps its state.
It does not run at application startup or through production migrations.

#### Ship, voyages, cabins, and passengers

Once backend health reports `UP`, run:

```sh
bash tests/local/load-fictional-data.sh
```

This loader uses the local Compose database, refuses a nonempty foundation dataset, and rolls back failed loads.
Do not delete existing records to repeat it. These passenger records do not include login credentials.
The active voyage begins yesterday and ends three days from today. The planned voyage begins 25 days from today.
A completed voyage ended 31 days ago. It has no passengers.
The loader uses each voyage's ship-local date.

#### Passenger PINs

After the passenger records exist, run this in a terminal:

```sh
docker compose run --rm passenger-loader
```

The loader gives each fictional passenger a random 6-digit PIN and shows the PINs once in the terminal. It stores only hashes.
The loader requires the current fictional passenger records. It stops if passenger PINs already exist.
Ada, Ben, Faye, and Gus can sign in. Cy, Dee, and Eli cannot (PRD §7.1).
Sign in at the passenger portal with the booking reference and a printed PIN.
To keep the printed PINs for later, save them in `.local/demo-credentials.md`. Git ignores `.local/`. Never commit PINs.

#### Dining sessions

Load the fictional voyage and staff data first. Then run:

```sh
bash tests/local/load-dining-data.sh
```

The loader adds breakfast, lunch, and dinner at Fictional Coral Dining for each day of the active voyage.
It adds dinner at Fictional Harbor Grill, and past sessions at Fictional Coral Dining on the completed voyage.
The loader stops if dining sessions already exist.

#### Dining menus

After loading the fictional dining sessions, run `bash tests/local/load-menu-data.sh` to add menus, plans, and session changes.
The loader refuses when menus exist. Run `bash tests/local/make-menu-samples.sh` to create upload samples in `.local/menu-samples/`.
The samples include invalid files and the harmless EICAR antivirus test string. Keep this ignored directory local.

#### Dining entry scenarios (M3)

After the foundation, staff, passenger PIN, and dining loaders, run `bash tests/local/load-m3-data.sh`.
The loader creates fictional passengers, cards, staff accounts, reservations, and sessions relative to load time.
It writes credentials and the scenario tables to `.local/dining-scenarios.md` with mode `600`. It prints only that path.
Use Sam Lee for entry and menu checks. The file includes the menu-loader commands and sample-file results.
Run the checks promptly because session phases change with the server clock.
The loader refuses sessions that cross midnight or a reload before the previous scenarios end. It prints the next permitted time.
A later run replaces active fixture cards. The loader never runs at startup or through a migration.

### Everyday commands

| Action | Command |
|---|---|
| Start an existing installation | `docker compose up -d` |
| View application logs | `docker compose logs backend passenger staff` |
| Rebuild after source changes | `docker compose up --build -d <service>` |
| Stop the application | `docker compose down` |

For `<service>`, use `backend`, `passenger`, or `staff`. Runtime containers do not reload source changes automatically.
Stopping the application preserves the database volume. `docker compose down -v` deletes that volume.
Changing `.env` credentials does not update an existing PostgreSQL account. Existing databases require a separate account update.


## Run checks locally

Use Docker Compose and Bash, with internet access for image and scanner-database downloads.
Run the applicable commands from the repository root, sequentially. Do not run concurrent copies.

| Command | Purpose |
|---|---|
| `bash tests/ci/quality.sh` | Lint, Terraform format and validation, and lint-rejection checks |
| `bash tests/ci/verify.sh --local` | Backend, database, and frontend component tests |
| `bash tests/ci/verify.sh` | Full verification, including runtime builds, browser, proxy, fixtures, and CI failure probes |
| `bash tests/ci/security-checks.sh` | Security-policy, scanner-error, and redaction tests |
| `bash tests/ci/security.sh` | Secret and dependency scans |

Verification uses disposable databases and fictional credentials, separate from `.env` and the application database volume.
Verification uses `cruise-portal-ci`. Full verification also uses `cruise-portal-ci-proxy`. Neither project publishes application ports.

### Results

Local results are in the ignored `reports/` directory. Each script replaces its previous results.
Browser failure reports include screenshots and traces. Deliberate rejection probes have separate directories and must fail as expected.
GitHub retains available reports for 14 days. Interrupted runners can prevent report collection.

### GitHub workflow

The [workflow](.github/workflows/ci.yml) runs quality, build, and security jobs on pull requests targeting `main` and manual dispatch.
When a pull request changes only files under `docs/` or `.impeccable/`, or files that end in `.md`, the build job skips full verification and reports success. Manual dispatch always runs full verification.
CI does not deploy the application or require production credentials.

See [AGENTS.md](AGENTS.md) for verification and merge policy.
See [F-03 lint-tooling constraints](docs/reviews/F-03.md#lint-tooling-constraints) for parser compatibility and the security override.
The scripts under `tests/ci/` define check implementation details.

## Project structure

| Path | Purpose |
|---|---|
| `backend/` | Spring Boot modules, SQL migrations, and backend tests |
| `frontend/passenger/` | Passenger React application and component tests |
| `frontend/staff/` | Staff React application and component tests |
| `frontend/Dockerfile`, `frontend/nginx.conf` | Shared frontend build and web server configuration |
| `tools/swagger-ui/` | Local-only interactive API documentation |
| `tests/e2e/` | Playwright browser tests |
| `tests/local/` | Local loaders, disposable verification stack, and proxy tests |
| `tests/ci/`, `.github/workflows/` | Docker-based checks and GitHub workflow |
| `infra/bootstrap/`, `infra/main/` | Terraform for the AWS cloud deployment |
| `infra/secrets/`, `infra/server/` | Cloud secret setup and the server deploy scripts |
| [docs/](docs/) | Requirements, technical design, implementation plan, and feature contracts |
| [docs/design/](docs/design/) | Feature-specific interface designs |
| [docs/reviews/](docs/reviews/) | Task results, verification evidence, review notes, and approval status |
| `compose.yaml` | Local services, database storage, and optional test services |
| `compose.cloud.yaml` | Cloud server services: database, backend, and tunnel |
| `.env.example` | Local configuration template |
| `PRODUCT.md`, `DESIGN.md` | Product context and approved visual design decisions |
| `AGENTS.md` | Project instructions for coding agents |
