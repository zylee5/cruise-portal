# Cruise Portal

Cruise Portal provides passenger services and selected crew operations for one cruise ship across multiple voyages.

The planned Phase 1 features include dining and activity reservations, passenger itineraries, notifications, staff access, and manual payment records. Phase 1 uses fictional data only.

The current application provides two connection-status screens, a shared backend, and a local PostgreSQL database with Flyway migrations. Passenger and staff business services are not yet available.

The project uses two React and TypeScript applications, one Spring Boot modular monolith, and PostgreSQL. See the [PRD](docs/PRD_v1.2.md) for product requirements and the [TDD](docs/TDD_v0.17.md) for the technical design.

## Run locally

Install Docker Desktop with Docker Compose v2. Start Docker Desktop before you run the commands below. The container workflow requires no host installation of Java, Maven, or Node. Initial builds require internet access.

1. Open a terminal in the project root.
2. Copy the configuration template:

   ```sh
   cp -n .env.example .env
   ```

3. Set your local `POSTGRES_USER` and `POSTGRES_PASSWORD` values in `.env`.
4. Start the application:

   ```sh
   docker compose up --build -d
   ```

Git ignores `.env`. Do not commit this file. Do not use production credentials.

Open these URLs after startup:

| Application | URL |
|---|---|
| Passenger portal | <http://localhost:5173> |
| Staff portal | <http://localhost:5174> |
| Backend health | <http://localhost:8080/api/v1/health> |

Both portals should show **Connected to Cruise Portal.** Ports bind only to the local computer. PostgreSQL has no published host port.

The database starts with empty foundation tables. To load optional local demonstration records, follow the [fictional data instructions](docs/FICTIONAL_DATA.md).

View application logs:

```sh
docker compose logs backend passenger staff
```

After source changes, rebuild the affected service:

```sh
docker compose up --build -d <service>
```

Replace `<service>` with `backend`, `passenger`, or `staff`. Runtime containers do not reload source changes automatically.

Stop the application:

```sh
docker compose down
```

The database volume remains available after shutdown. Start the application again with `docker compose up -d`. The command `docker compose down -v` deletes the database volume.

Changing credentials in `.env` does not change an existing PostgreSQL account. Existing databases require a separate account update.

## Project structure

| Path | Purpose |
|---|---|
| `backend/` | Spring Boot application, business modules, SQL migrations, and backend tests |
| `frontend/passenger/` | Passenger React application and component tests |
| `frontend/staff/` | Staff React application and component tests |
| `frontend/Dockerfile` and `frontend/nginx.conf` | Shared frontend container build and web server configuration |
| `tests/e2e/` | Playwright browser tests |
| `tests/local/` | Disposable verification stack and proxy transport tests |
| `tests/ci/` and `.github/workflows/` | Docker-based CI checks. See [CI instructions](docs/CI.md). |
| [docs/](docs/) | Requirements, technical design, and implementation plan |
| [docs/design/](docs/design/) | Feature-specific interface designs |
| [docs/reviews/](docs/reviews/) | One task report per task, with implementation summaries, automated and manual verification, issues, and approval status |
| `compose.yaml` | Local application services, database storage, and optional test services |
| `.env.example` | Local configuration template |
| `PRODUCT.md` and `DESIGN.md` | Product context and approved visual design decisions |
| `AGENTS.md` | Project instructions for coding agents |
