# Cruise Portal

Phase 1 starts with one Spring Boot modular monolith and two separate React + TypeScript + Vite applications. This is the F-01 runnable foundation, approved by the developer on 31 October 2026. It does not yet provide passenger or staff services.

The approved baseline is [PRD v1.2](docs/PRD_v1.2.md), [TDD v0.17](docs/TDD_v0.17.md), and [Phase 1 plan v1.3](docs/IMPLEMENTATION_PLAN_Phase1.md). PostgreSQL, Flyway, and the full local development configuration belong to F-02. Authentication and business operations follow their own approval gates.

## Run locally

Install and start Docker Desktop with Docker Compose v2. No host Java, Maven, or Node installation is needed for the container workflow. Initial builds need internet access to download dependencies and images. No credentials or environment file are needed for F-01.

```sh
docker compose up --build -d backend passenger staff
```

Open:

- Passenger application: <http://localhost:5173>
- Staff application: <http://localhost:5174>
- Backend health: <http://localhost:8080/api/v1/health>

Both portals should show **Connected to Cruise Portal.** Each sends a same-origin request to `/api/v1/health`; its local Nginx proxy forwards that request to the single backend. Health returns `{"status":"UP"}` without internal details. This public infrastructure endpoint is separate from the future protected `/api/v1/passenger` and `/api/v1/staff` namespaces. Other Actuator endpoints are not exposed.

Ports bind only to the host loopback interface. This is local HTTP verification; it does not establish cloud TLS, session security, or ship-local operation.

```sh
docker compose logs backend passenger staff
docker compose down
```

## Verify

Build and run the containerized backend and frontend test suites:

```sh
docker compose --profile test build backend-test passenger-test staff-test browser-test
docker compose --profile test run --rm backend-test
docker compose --profile test run --rm passenger-test
docker compose --profile test run --rm staff-test
```

With the three runtime services running, run the browser checks:

```sh
docker compose --profile test run --rm browser-test
```

The backend tests start a real HTTP server, check health and hidden management endpoints, assert the exact ten-module inventory, and run `ApplicationModules.verify()`. Frontend tests cover health success, HTTP/network/JSON failures, invalid and unhealthy responses, retry, pending state, timeout, and cancellation on unmount. Chromium tests cover both portal origins at phone and desktop sizes, backend responses, keyboard activation, horizontal overflow, browser errors, and failure recovery.

Manual review:

1. Open both portal URLs. Check their distinct titles and successful service connection.
2. Use Tab and Enter to activate **Check again**. Repeat at a narrow phone width.
3. Run `docker compose stop backend`. In each portal, select **Check again**; check the error and available retry.
4. Run `docker compose start backend`. After startup, select **Check again** and check that both portals reconnect.

## Structure and module rules

- `backend/`: Maven project; Java 25, Spring Boot 4.1.2, Spring Modulith 2.1.2.
- `frontend/passenger/` and `frontend/staff/`: independent package manifests, lockfiles, Vite builds, and tests. Source Sans 3 is bundled from npm, with no runtime font-service dependency.
- `tests/e2e/`: containerized Playwright checks.
- `compose.yaml`: minimal F-01 runtime and opt-in verification containers.

The ten feature packages under `com.cruiseportal` are `voyage`, `passenger`, `staffaccess`, `dining`, `activity`, `notification`, `payment`, `passengerexperience`, `dashboard`, and `audit`. Their `@ApplicationModule` declarations allow only the dependency directions in TDD Section 2.3, scoped to the owner's `api` named interface. Audit has no outgoing module dependencies. Private module marker classes keep empty modules discoverable. The `api` packages reserve the approved public boundary; feature contracts will define real interfaces and record DTOs. Do not add placeholder business APIs, entities, repositories, or cross-module private imports.

For optional host development, use Java 25 + Maven 3.9 (`mvn -f backend/pom.xml spring-boot:run`) and Node 24 (`npm ci` then `npm run dev` within each frontend directory). The two Vite servers use ports 5173/5174 and proxy `/api/v1` to localhost:8080. Container builds are the required verification path.

F-01 is approved and marked complete in the implementation plan. Later tasks follow the plan's separate review and approval gates.
