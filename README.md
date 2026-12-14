# JET Backend

## What JET is

JET is a backend for university course registration and tuition payment workflows. It provides authenticated REST APIs for users, academic records, registration, and payments.

## Active roles and scope

The active roles are `SUPER_ADMIN`, `IT_ADMIN`, `REGISTRAR`, `DEAN`, `BURSAR`, `ACCOUNTANT`, and `STUDENT`. `HOD` remains defined but dormant; requests from that role to `/api/**` are rejected by the security rules.

The credit-ledger track is paused and is not part of this release. Bank transfer is out of V1; payment uses the active online payment flow.

## Tech stack

- Java 21 and Spring Boot 3.5
- Spring MVC, Spring Data JPA, Spring Security, and Bean Validation
- PostgreSQL
- JWT authentication
- Maven, with OpenCSV and Spring Mail integrations
- OpenAPI and Swagger UI for generated API documentation

## Configuration

Configure these environment-variable names in the runtime environment; this README intentionally contains no values:

`SPRING_PROFILE`, `SPRING_DATASOURCE_URL`, `DB_USERNAME`, `DB_PASSWORD`, `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE`, `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_AUTH`, `SMTP_SSL_ENABLE`, `SMTP_STARTTLS_ENABLE`, `SMTP_STARTTLS_REQUIRED`, `SMTP_CONNECTION_TIMEOUT_MS`, `SMTP_TIMEOUT_MS`, `SMTP_WRITE_TIMEOUT_MS`, `ACTIVATION_TOKEN_EXPIRATION`, `FRONTEND_ACTIVATION_BASE_URL`, `SMTP_FROM_EMAIL`, `SMTP_SENDER_NAME`, `ACTIVATION_OUTBOX_ENCRYPTION_KEY`, `ACTIVATION_OUTBOX_POLL_INTERVAL_MS`, `ACTIVATION_OUTBOX_BATCH_SIZE`, `ACTIVATION_OUTBOX_MAX_ATTEMPTS`, `ACTIVATION_OUTBOX_INITIAL_RETRY_DELAY`, `ACTIVATION_OUTBOX_MAX_RETRY_DELAY`, `ACTIVATION_RESEND_COOLDOWN`, `ACTIVATION_RESEND_WINDOW`, `ACTIVATION_RESEND_MAXIMUM`, `ACTIVATION_PASSWORD_MIN_LENGTH`, `JWT_SECRETKEY`, `ADMIN_EMAIL`, `ADMIN_PASSWORD`, `PAYSTACK_SECRET_KEY`, `RENDER_EXTERNAL_URL`, and `SPRINGDOC_ENABLED`.

## Running locally

Use the local Spring profile and process-local environment variables for machine-specific configuration. The tracked `application-local.example.yml` can be copied into the ignored local configuration file; do not commit local credentials. Start the application with `.\mvnw.cmd spring-boot:run`.

## Running tests

Run tests only against an empty, dedicated `jet_test` database. Never point tests at the development database. Set database and SMTP variables in the current PowerShell process; use a Hikari maximum pool size of at least 3 and leave `SMTP_USERNAME` and `SMTP_PASSWORD` blank. Run `.\mvnw.cmd test`.

## Manual SQL setup

Apply the manual SQL scripts in `src/main/resources/db/manual` in numeric order: `001_account_activation.sql`, `002_webhook_event_identity.sql`, `003_revoked_access_tokens.sql`, `004_auth_sessions.sql`, and `005_registration_registrar_clearance.sql`. The production profile uses `ddl-auto: validate`, so script 005 must be applied before deploying that profile.

## Deployment

Deploy the service on Render with Supabase PostgreSQL. Configure the database connection to use the Supabase session pooler on port 5432, and provide required configuration through the deployment environment. Keep real production API documentation disabled.

## API documentation

When enabled, generated OpenAPI JSON is at `/v3/api-docs` and Swagger UI is at `/swagger-ui/index.html`. Both are controlled by `SPRINGDOC_ENABLED`; it defaults off in the base and production profiles. Enable it for local development through the local example configuration or for pre-production through the deployment environment. Leave it off in real production.

## Project structure

- `src/main/java/com/kad/jet`: application code, organized by feature
- `src/main/resources`: Spring configuration and runtime resources
- `src/main/resources/db/manual`: ordered manual database scripts
- `src/test/java`: unit, MVC-slice, and integration tests
- `pom.xml`: dependencies and build configuration
- `mvnw` and `mvnw.cmd`: Maven wrapper launchers
