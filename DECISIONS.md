# Design decisions

Format: decision, alternatives considered, reason.

## D1: Spring Boot 4.2 on Java 17

- **Decision:** Spring Boot 4.2.0, compiled for Java 17 (`<java.version>17</java.version>`).
- **Alternatives:** Spring Boot 3.x.
- **Reason:** The task requires Java 17 and Spring. Spring Initializr no longer offers 3.x, and Boot 4 still supports Java 17 as its minimum version.

## D2: Secrets only in `.env`

- **Decision:** DMS URL, API key and repository ID come from environment variables (`.env`, gitignored). The default target is the local Mockoon mock.
- **Alternatives:** Values in `application.yml`.
- **Reason:** The repository is public. `.env.example` documents the variables without real values.

## Where I corrected the AI

_Filled in during development._
