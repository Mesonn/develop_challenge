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

_TODO: Orthanc (PACS), BridgeLink, Mockoon (DMS mock), LIDC-IDRI test data._

## 4. Design decisions

See [DECISIONS.md](DECISIONS.md) for the full log. Summary:

_TODO: document unit, study completeness, duplicate prevention, shared Push/Pull path._

## 5. Known limitations and next steps

_TODO_

## 6. AI-assisted development

This project was built with Claude Code as a pair programmer. Every generated file was reviewed before
committing; corrections are listed in [DECISIONS.md](DECISIONS.md#where-i-corrected-the-ai).
