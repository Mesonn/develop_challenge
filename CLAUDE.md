# Project rules

- Java 17, Spring Boot 4.2 (3.x is no longer offered by Spring Initializr; 4.x supports Java 17), Maven Wrapper (`./mvnw`).
- dcm4che for DICOM parsing and the SCU side (C-ECHO / C-FIND / C-MOVE). Get it from the dcm4che Maven repo and check a new version in a scratch build first.
- DICOM SCP runs in BridgeLink (channel export in `/bridgelink`). Spring manages config and deployment via the BridgeLink REST API.
- Never commit secrets. Config via `application.yml` + env vars (`.env` is gitignored, `.env.example` has placeholders).
- Never read the credentials file in `~/dev_challenge/` (the `.txt`).
- Small steps: one feature, then tests, then a commit with a clear message.
- No data loss: never delete received files before the DMS upload is confirmed.
- Meaningful logs (SLF4J) with StudyInstanceUID / SOPInstanceUID. Never log patient names or birth dates.
- Explain the plan before writing code. Keep it simple; no unnecessary dependencies.
- Comment non-obvious design decisions in code; record them in `DECISIONS.md`.
- Only public, anonymized test data (LIDC-IDRI). DICOM files are gitignored.
