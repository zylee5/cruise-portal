# Fictional foundation data

F-04 provides one fictional ship, two voyages, three cabins, two booking groups, and five passengers.
The [approved contract](contracts/F-04-fictional-data.md) defines the schema and scope.
Migrations create empty tables. Backend startup does not load fictional records.

## Load the local records

Prerequisites: Docker Compose, Bash, and the existing authorized database credentials in the ignored `.env` file.
Use the repository root as the working directory.

1. Start the local application:

   ```sh
   docker compose up --build -d
   ```

2. Wait for [backend health](http://localhost:8080/api/v1/health) to return `{"status":"UP"}`.
3. Load the fictional records:

   ```sh
   bash tests/local/load-fictional-data.sh
   ```

The loader targets only the `postgres` service and `cruise_portal` database in the repository's local Compose configuration.
It accepts no database arguments. `COMPOSE_PROJECT_NAME` selects an isolated local project when needed.
The loader uses the container's configured database user. It does not print credentials.
It refuses any nonempty foundation dataset. A failure rolls back the transaction.
Do not remove existing records to repeat the loader.

## Inspect the records

Run this read-only query:

```sh
docker compose exec postgres sh -eu -c 'psql -X -U "$POSTGRES_USER" -d cruise_portal -c "SELECT g.booking_reference, p.given_name, p.participation_active, p.onboard FROM passenger_passenger p JOIN passenger_booking_group g ON g.id = p.booking_group_id ORDER BY p.given_name"'
```

| Passenger | Booking reference | Participation active | Onboard |
|---|---|---|---|
| Ada Fictional | FICTIONAL-NOV-001 | true | true |
| Ben Fictional | FICTIONAL-NOV-001 | true | false |
| Cy Fictional | FICTIONAL-NOV-001 | false | false |
| Dee Fictional | FICTIONAL-DEC-001 | true | true |
| Eli Fictional | FICTIONAL-DEC-001 | true | false |

The records use fixed demonstration dates. They do not follow the current calendar automatically.
Ada has an earlier closed cabin assignment. Ada and Ben share a cabin. Cy has another cabin in the same group.
Eli has no assignment. Dee uses a separate voyage-specific passenger record.
These records provide no login credentials. F-09 adds passenger authentication.
No passenger workflow or eligibility calculation is available in F-04.

## Automated verification

Run the full local [CI verification](CI.md), or run the loader and packaging checks separately:

```sh
bash tests/local/verify-fictional-data.sh
```

The standalone command creates and removes a disposable Compose project with fictional test credentials.
It verifies empty startup, runtime fixture exclusion, explicit loading, reload refusal, and argument refusal.
Database constraint, concurrency, and rollback tests run through `bash tests/ci/verify.sh`.
