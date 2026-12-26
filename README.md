# OneTicket-Catalogue

Catalogue is the Kotlin/Spring Boot service that owns venue and event data.

## Local configuration

The service uses Spring Boot datasource properties to connect to its own PostgreSQL database. Environment variables override the local defaults shown below.

| Environment variable | Required | Local default | Purpose |
| --- | --- | --- | --- |
| `SERVER_PORT` | No | `8081` | HTTP port used by the Catalogue process. The local default avoids Keycloak, which publishes host port `8080`. |
| `SPRING_DATASOURCE_URL` | No | `jdbc:postgresql://localhost:5433/catalogue` | JDBC URL for the Catalogue database. |
| `SPRING_DATASOURCE_USERNAME` | No | `catalogue` | PostgreSQL account used by Catalogue. |
| `SPRING_DATASOURCE_PASSWORD` | Yes | None | Password for the Catalogue PostgreSQL account. Do not commit this value. |
| `CATALOGUE_CORS_ALLOWED_ORIGINS` | No | `http://localhost:5173` | Comma-separated exact browser origins allowed to call the API (CORS). The default is the local web page. `*` is refused at boot. |

Start PostgreSQL from the central `OneTicket-Main` Compose project before running Catalogue locally. The database publishes no host port in `compose.yaml`: add `ports: ["127.0.0.1:5433:5432"]` to `catalogue-db` in `compose.dev.yaml`, then run `docker compose -f compose.yaml -f compose.dev.yaml up -d catalogue-db`. Set `SPRING_DATASOURCE_PASSWORD` in the IntelliJ run configuration or in the shell environment. Its value should match `CATALOGUE_DB_PASSWORD` in the central, untracked `.env` file.

Spring Boot does not load `.env` files automatically. When Catalogue is added as a service to the central Compose project, Compose must explicitly pass the values from its `.env` file to the Catalogue container. Inside Compose, the JDBC URL must use the Compose service name and container port, for example `jdbc:postgresql://catalogue-db:5432/catalogue`, rather than the host-local URL above.

Containers have separate network namespaces, so different services may listen on the same internal port. Only host-published ports need to be unique. For example, a container may listen on `8080` while Compose publishes it as `8081:8080`; `SERVER_PORT` controls the port Spring listens on inside that container.

For PowerShell, set the password for the current terminal session before running the service:

```powershell
$env:SPRING_DATASOURCE_PASSWORD = "<value of CATALOGUE_DB_PASSWORD from OneTicket-Main/.env>"
.\gradlew.bat bootRun
```

## Database schema

Flyway applies the migrations in `src/main/resources/db/migration` at start-up (`V1__venues_events.sql` creates `venues` and `events`, `V2__idempotency_keys.sql` the idempotency key store, `V3__keyset_indexes_and_event_times.sql` adds indexes and the sales-before-start check); Hibernate only validates the schema.

## API

Every route is under `/api/v1`; the contract is [`docs/catalogue_api.yaml`](docs/catalogue_api.yaml). The tests fail if a served route is missing from it, or if an operation lacks an `operationId` or a parameter/schema lacks a description. Errors are `application/problem+json` with a stable `code`. A body with a missing, `null` or invalid field answers `422 VALIDATION_FAILED`; unparseable JSON, unknown fields and wrong JSON types answer `400 MALFORMED_REQUEST`. Event times must fall between years 0001 and 9999 and are stored with microsecond precision.

| Method and path | Auth | Description |
| --- | --- | --- |
| `GET /api/v1/venues` | Public | One page of venues. Supports `city`, `country`, `sort` (`name` or `-name`), `limit` and `cursor`. |
| `GET /api/v1/venues/{venueId}` | Public | One venue with `ETag` and public cache headers. `If-None-Match` can return `304`; an unknown id returns `404 VENUE_NOT_FOUND`. |
| `GET /api/v1/events` | Public | One page of events `{items, nextCursor, limit}`, with `Cache-Control: public, max-age=300`. |
| `GET /api/v1/events/{eventId}` | Public | One event, with `Cache-Control: public, max-age=300` and a strong `ETag` (`"v{event version}-{venue version}"`); `If-None-Match` answers `304` while the ETag matches. Unknown id: `404 EVENT_NOT_FOUND`. |
| `POST /api/v1/events` | Public | Creates an event at an existing venue; requires `Idempotency-Key` header (UUID). Returns `201 Created` with `Location` and `ETag`. Validation: `salesOpenAt` must precede `startsAt` (422 `VALIDATION_FAILED`), valid `venueId` required (422 `VENUE_NOT_FOUND`). |
| `PUT /api/v1/events/{eventId}` | Public | Replaces the whole event; every field required. Returns `200` with the event and its new `ETag`. |
| `PATCH /api/v1/events/{eventId}` | Public | JSON Merge Patch (`Content-Type: application/merge-patch+json`); absent fields are kept, `null` or an empty patch answers `422`. Returns `200` with the new `ETag`. |
| `DELETE /api/v1/events/{eventId}` | Public | Deletes the event: `204`, then `404` when repeated. |
| `POST /api/v1/venues` | Public | Creates a venue; requires `Idempotency-Key` header (UUID). Returns `201 Created` with `Location` and `ETag: "v0"`. Validation: `country` must be ISO 3166-1 alpha-2 (422 `VALIDATION_FAILED`), `timeZone` must be a valid IANA zone (400 `MALFORMED_REQUEST`). |

`PUT`, `PATCH` and `DELETE` on an event work only before its sales open (`409 SALES_OPEN` afterwards). `If-Match` is optional: when sent and no longer current, the answer is `412 EVENT_VERSION_MISMATCH`. Authentication is not implemented yet, so the organizer role and event ownership required by the contract are not enforced.

`GET /api/v1/events` query parameters, all optional:

- `fromDate` (inclusive), `toDate` (exclusive): ISO 8601 timestamps with an explicit offset; in a query string the `+` must be sent as `%2B`.
- `title` (contains, case-insensitive), `city` and `genre` (case-insensitive), `country` (ISO 3166-1 alpha-2), `venueId`.
- `sort`: `startsAt` (default), `-startsAt`, `title`, `-title`; ties are broken by ascending event id.
- `limit`: default 50, clamped to 200 (`catalogue.pagination.*`); the served value is echoed in `limit`.
- `cursor`: the `nextCursor` of the previous page, valid only with the same filters and sort; `nextCursor` is `null` on the last page.

Each event's `startsAt` carries the UTC offset in force at its venue (`venue.timeZone`); `salesOpenAt` is an instant to show in the reader's time zone. Invalid parameters answer `400 MALFORMED_REQUEST`.

```sh
curl 'http://localhost:8081/api/v1/events?fromDate=2029-09-01T00:00:00%2B02:00&limit=2'
```

## Tests

`./gradlew test` needs Docker: the integration tests start a throw-away PostgreSQL with Testcontainers, so they pass without the central Compose project and on GitHub Actions (workflow `CI`, same as Payments). They do not read `SPRING_DATASOURCE_PASSWORD`.
