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

## Try the demo

| Site | Address |
|---|---|
| Passenger portal | <https://passenger.moonvoyager.dev> |
| Staff portal | <https://staff.moonvoyager.dev> |

- The site runs Monday to Friday, 08:30 to 20:00 Malaysia time (UTC+8). At other times it is offline.
- The demo is shared. You can see changes that other visitors make.
- All data resets at 08:35, 12:35, and 16:35 Malaysia time. All people and data are fictional.
- There are two sets of accounts. If sign-in says that an account is temporarily restricted, use the other set.

### Staff accounts

| Role | Set 1 | Set 2 | Password |
|---|---|---|---|
| Administrator | `STAFF-000001` | `STAFF-000004` | `RoyalMariner-Admin-1` / `RoyalMariner-Admin-2` |
| Restaurant manager | `STAFF-000002` (Rasa Dining Room) | `STAFF-000005` (Tide & Grill) | `RoyalMariner-Manager-1` / `RoyalMariner-Manager-2` |
| Entry host | `STAFF-000003` (Rasa Dining Room) | `STAFF-000006` (Tide & Grill) | `RoyalMariner-Host-1` / `RoyalMariner-Host-2` |

The published accounts refuse changes that would stop other visitors from using them, for example a disabled account or a new password.
To try those actions, use the practice accounts in the staff list: Arjun Nair, Siti Hajar binti Osman, Ong Kok Leong, Rachel Yeoh Pei Shan, and Sarah Mitchell.

### Passenger accounts

Sign in with the booking reference and a personal PIN. Entry hosts enter the cruise card number to check in a guest.

| Booking reference | Passenger | PIN | Cruise card |
|---|---|---|---|
| `RM-7K2Q4M` | Kenneth Wong Chee Keong | `472915` | `CC-RM00000000000101` |
| `RM-7K2Q4M` | Siew Lan Chan | `836204` | `CC-RM00000000000102` |
| `RM-7K2Q4M` | Jun Hao Wong (child) | `591738` | `CC-RM00000000000103` |
| `RM-4P8V2T` | Ahmad Faizal bin Yusof | `628401` | `CC-RM00000000000201` |
| `RM-4P8V2T` | Farah Nadia binti Kamal | `905317` | `CC-RM00000000000202` |
| `RM-4P8V2T` | Aiman bin Ahmad Faizal (child) | `314862` | `CC-RM00000000000203` |
| `RM-9D3H6W` | Rajesh Kumar a/l Muthu | `270593` | — |

### Things to try

1. **Reserve dinner.** Sign in to the passenger portal as Kenneth. Reserve a later sitting for the group. A child can attend but cannot manage a reservation.
2. **Check in a guest.** Sign in as the Set 1 entry host. Open the current Rasa Dining Room sitting and enter Kenneth's cruise card.
3. **Plan the menus.** Sign in as the Set 1 restaurant manager. Change a session or the menu plan, then see the change as a passenger.
4. **Manage staff.** Sign in as an administrator. Change roles and venue access for a practice account. Try the same change on a published account to see the protection.
5. **See a refusal.** Sign in as Rajesh. His voyage participation is inactive, so sign-in is refused.

The [TDD](docs/TDD_v0.17.md), the [feature contracts](docs/contracts/), and the [task reports](docs/reviews/) explain the design and the verification of each feature.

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
   bash tools/local/prepare-staff-secrets.sh
   bash tools/local/prepare-passenger-secret.sh
   ```

6. Generate development TLS material once:

   ```sh
   bash tools/local/prepare-staff-tls.sh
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
| Local Dev Panel (opt-in) | <https://localhost:5174/dev/> | Local fixture UI (`docker compose up -d dev-panel`) |
| Backend health | <https://passenger.localhost:5173/api/v1/health> | Status `UP` |

Ports bind only to the local computer. PostgreSQL has no published host port.
The passenger portal uses the host name `passenger.localhost`, which also points to the local computer. Browsers keep saved passwords per host name. A separate name stops the browser from offering a staff login saved for `localhost` in the passenger PIN field.
Swagger UI uses the current browser session and supplies CSRF tokens automatically.
The raw API descriptions are `/api/v1/staff/openapi` and `/api/v1/passenger/openapi`.

### Load the demo data

The database starts with empty application tables. To load the demo dataset, run:

```sh
bash tools/local/load-demo-data.sh
```

The command asks you to type `RESET`. It deletes all local data and loads the same dataset as the cloud site, in one transaction. A failed run changes nothing.
The published accounts and the things to try are in [Try the demo](#try-the-demo).

To create upload samples for menu files, run `bash tools/local/make-menu-samples.sh`. The samples go to the ignored `.local/menu-samples/` directory.
They include invalid files and the harmless EICAR antivirus test string. Keep this directory local.

### Staff operator CLI

Use the staff operator CLI to bootstrap the first administrator on an empty database, grant or revoke administrative permissions, or issue a break-glass temporary password when no administrator can sign in. It runs inside the production `backend` runtime image without starting the web server.

Locally:

```sh
bash tools/local/staff-cli.sh bootstrap-admin
bash tools/local/staff-cli.sh grant-admin STAFF_ID PERMISSION...
bash tools/local/staff-cli.sh revoke-admin STAFF_ID PERMISSION...
bash tools/local/staff-cli.sh reset-password STAFF_ID
bash tools/local/staff-cli.sh disable STAFF_ID "Reason"
bash tools/local/staff-cli.sh reactivate STAFF_ID
```

On the demo server (from an interactive operator shell, so one-time passwords are not written to automation logs):

```sh
sudo bash /opt/cruise-portal/staff-cli.sh bootstrap-admin
sudo bash /opt/cruise-portal/staff-cli.sh grant-admin STAFF_ID PERMISSION...
sudo bash /opt/cruise-portal/staff-cli.sh revoke-admin STAFF_ID PERMISSION...
sudo bash /opt/cruise-portal/staff-cli.sh reset-password STAFF_ID
sudo bash /opt/cruise-portal/staff-cli.sh disable STAFF_ID "Reason"
sudo bash /opt/cruise-portal/staff-cli.sh reactivate STAFF_ID
```

- `bootstrap-admin` refuses to run if an `ACTIVE` or `PENDING_ACTIVATION` account already holds `staff.accounts.manage`. It prompts interactively for identity details, grants all five administrative permissions, and prints the Staff ID and a one-time 24-hour temporary password.
- `grant-admin` and `revoke-admin` accept one or more of these administrative permissions:
  - `audit.read` — Read central audit records
  - `staff.accounts.manage` — Create and manage staff accounts
  - `staff.roles.manage` — Create and manage shared venue roles
  - `staff.assignments.manage` — Manage staff venue assignments
  - `dining.restaurants.manage` — Create and edit restaurants and manage all dining sessions
- `revoke-admin` refuses to remove `staff.accounts.manage` from the last `ACTIVE` account administrator.
- `reset-password` works on any non-`ARCHIVED` staff account, prints a generated 24-hour temporary password once, ends the account's active sessions, and preserves its state.
- On the public demo server, scheduled demo resets replace all data at 08:35, 12:35, and 16:35 Malaysia time.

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
| `frontend/Dockerfile` | Shared frontend build |
| `frontend/nginx/` | Web server configuration: the image default, `local/`, and `demo/` |
| `tools/local/` | Scripts that you run by hand for local setup, demo data, and staff passwords |
| `tools/swagger-ui/` | Local-only interactive API documentation |
| `tests/e2e/` | Playwright browser tests |
| `tests/verify/` | Disposable verification stack and fixture checks |
| `tests/proxy/` | Local and demo nginx proxy tests |
| `tests/deploy/` | Demo server script tests |
| `tests/quality/` | ESLint image for the quality checks |
| `tests/ci/`, `.github/workflows/` | Docker-based checks and GitHub workflow |
| `infra/bootstrap/` | Terraform for the shared AWS account setup: state storage and the GitHub deploy role |
| `infra/demo/` | The `demo` cloud environment: Terraform, Compose file, secret setup, and server scripts |
| [docs/](docs/) | Requirements, technical design, implementation plan, and feature contracts |
| [docs/design/](docs/design/) | Feature-specific interface designs |
| [docs/reviews/](docs/reviews/) | Task results, verification evidence, review notes, and approval status |
| `compose.yaml` | The `local` environment: services, database storage, and optional test services |
| `.env.example` | Local configuration template |
| `PRODUCT.md`, `DESIGN.md` | Product context and approved visual design decisions |
| `AGENTS.md` | Project instructions for coding agents |
