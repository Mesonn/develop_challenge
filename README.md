# DICOM → d.velop DMS Gateway

A DICOM node that receives imaging studies from a PACS and archives them in the d.velop DMS.
It supports two modes that share one ingest path:

- **Push**: the PACS sends studies to us (C-ECHO SCP, C-STORE SCP).
- **Pull**: we periodically query the PACS and let it send new studies to us (C-ECHO / C-FIND / C-MOVE SCU).

```
Orthanc (PACS) ──C-ECHO/C-STORE──▶ BridgeLink channel ──▶ Spring app ──REST──▶ d.velop DMS
      ▲                                                       │
      └──────────── C-ECHO / C-FIND / C-MOVE (Pull) ◀─────────┘
```

> Status: work in progress.

## 1. Quick start

_TODO_

## 2. Configuration

_TODO_

## 3. Test environment

Everything runs in Docker (`docker compose up -d`):

| Service | Role | Address |
|---|---|---|
| **Orthanc** | Test PACS, AE `ORTHANC` | Web UI http://localhost:8042, DICOM port 4242 |
| **BridgeLink** 26.9.0 | Integration engine that runs our DICOM listener channel, AE `DMSGATEWAY` | Admin API https://localhost:8443, DICOM port 11112 |
| **Mockoon** | Mock of the d.velop DMS API ([mockoon/dms-mock.json](mockoon/dms-mock.json)) | http://localhost:3001 |

The DMS mock answers the calls the gateway uses (upload, create document, search) for repository `mock-repository`
with any API key, and also the typical errors (401, 403, 404, 400). See [docs/dms-api.md](docs/dms-api.md) for the
API calls and a curl walkthrough.

Orthanc knows our node as modality `gateway` (`DMSGATEWAY` @ `bridgelink:11112`). It is the target for both
C-STORE (Push) and C-MOVE (Pull).

**Test data:** a small public, anonymized subset of [LIDC-IDRI](https://www.cancerimagingarchive.net/collection/lidc-idri/)
(2 patients, 3 studies, 136 instances: CT and DX):

```bash
./scripts/download-testdata.sh   # ~90 MB via the public TCIA REST API, into ./testdata (gitignored)
./scripts/load-testdata.sh       # uploads them into Orthanc
```

Notes on the data: the anonymization sets every Study Date to `20000101` and leaves the Accession Number
empty. The Pull query range must therefore include the year 2000, and empty fields are handled as "missing".

## 4. Design decisions

See [DECISIONS.md](DECISIONS.md) for the full log. Summary:

_TODO: document unit, study completeness, duplicate prevention, shared Push/Pull path._

## 5. Known limitations and next steps

_TODO_

## 6. AI-assisted development

This project was built with Claude Code as a pair programmer. Every generated file was reviewed before
committing; corrections are listed in [DECISIONS.md](DECISIONS.md#where-i-corrected-the-ai).
