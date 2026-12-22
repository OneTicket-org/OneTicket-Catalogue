# OneTicket-Catalogue

Catalogue service of the OneTicket platform: owns venue and event data; serves reads and idempotent creation under `/api/v1`.

Full project documentation (architecture, other services, conventions) lives in the main repository:
https://github.com/OneTicket-org/OneTicket-Main

## Stack

Kotlin 2.3 on Java 25, Spring Boot 4.1 (Web MVC, Data JPA, Flyway, Validation, Actuator), PostgreSQL. Build with the Gradle wrapper (`./gradlew`).

## Layout

- `src/main/kotlin/org/oneticket/catalogue` — service code: `events` (HTTP layer), `service`, `store` (persistence), `domain`, `errors`, `config`
- `src/main/resources/db/migration` — Flyway migrations (`V<n>__<name>.sql`); Hibernate only validates the schema, so every schema change needs a new migration
- `src/main/resources/application.properties` — local defaults, overridden by environment variables (see `README.md`)
- `src/test/kotlin/org/oneticket/catalogue` — unit and Testcontainers integration tests
- `docs/catalogue_api.yaml` — OpenAPI contract of this service
- `Dockerfile`, `.github/workflows` — image build, `CI`, image publishing

## Commands

- `./gradlew build` — compile and test
- `./gradlew test` — needs Docker (Testcontainers starts a throw-away PostgreSQL); does not need the central Compose project or `SPRING_DATASOURCE_PASSWORD`
- `./gradlew bootRun` — needs PostgreSQL from `OneTicket-Main` Compose and `SPRING_DATASOURCE_PASSWORD` set; listens on `8081`

## Conventions

- Keep `docs/catalogue_api.yaml` in sync with the code: tests fail if a served route is missing from it, or if an operation lacks an `operationId` or a parameter/schema lacks a description.
- Errors are `application/problem+json` with a stable `code` (e.g. `EVENT_NOT_FOUND`, `MALFORMED_REQUEST`); do not change existing codes.
- Never commit secrets; the DB password comes from the environment only.
- Update `README.md` when configuration, endpoints, or run instructions change.
