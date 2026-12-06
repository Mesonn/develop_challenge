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

## D3: BridgeLink channel = DICOM Listener → HTTP Sender (raw bytes, queued)

- **Decision:** One channel ([bridgelink/channel/dicom-gateway-listener.xml](bridgelink/channel/dicom-gateway-listener.xml)).
  The source is a DICOM Listener (C-ECHO + C-STORE SCP). The destination is an HTTP POST of each received instance
  (`${message.rawData}`, sent as binary `application/dicom`) plus the header `X-Calling-AET` to the gateway app.
  The destination queues on failure and retries every 10 s.
- **Alternatives:** (a) Parse DICOM/build DMS calls inside BridgeLink (JavaScript transformers). (b) Write files to a shared volume.
- **Reason:** BridgeLink does what it is good at: the DICOM network protocol and reliable message buffering. Its message
  store + queue means nothing is lost if the app is down. Business logic (grouping, dedup, DMS API) stays in tested
  Java code. HTTP keeps the coupling explicit and testable (vs. polling a shared folder).
- **How the XML was made:** generated with BridgeLink's own model classes ([bridgelink/tools/GenerateChannel.java](bridgelink/tools/GenerateChannel.java))
  so all ~180 default values are valid. The app fills `{{AE_TITLE}}`, `{{DICOM_PORT}}`, `{{INGEST_URL}}` and
  imports/deploys it via the BridgeLink REST API. The fixed channel ID makes a re-deploy update the same channel.
- **Measured:** 133 CT instances in 43 s (~3/s) through BridgeLink. Fine for the challenge; see Part D for scaling.
- **Retry rules** (added in step 5, after testing failures with the real app): the HTTP Sender queues *every* response
  ≥ 400 and retries it forever. A response transformer ends a message as **ERROR** when the app answers **400**
  (data that can never be stored → no poison-message loop; visible in the BridgeLink dashboard, can be reprocessed).
  5xx and "no connection" stay **QUEUED** and are retried. When in doubt the channel retries: it never drops data.
- **Heap:** BridgeLink's default `-Xmx256m` is too small for DICOM. A queued 7 MB X-ray is re-read from its database as
  Base64 text and every retry failed with `OutOfMemoryError`. docker-compose sets 2 GB (`MP_VMOPTIONS`).

## D4: Reject unknown calling AE titles at association level (BridgeLink extension)

- **Decision:** A small BridgeLink extension ([AllowedCallingAeDicomConfiguration](bridgelink/extension/src/io/github/mesonn/bridgelink/AllowedCallingAeDicomConfiguration.java))
  plugs into the official hook `DICOMConfiguration` and sets dcm4che2's `preferredCallingAETitle`. Unknown senders get
  **A-ASSOCIATE-RJ** (calling AE not recognized). The allowed list lives in BridgeLink's configuration map
  (`gateway.allowedCallingAeTitles`), which the app writes on deploy. Built into the image by [bridgelink/Dockerfile](bridgelink/Dockerfile).
- **Alternatives:** (a) A filter in the channel on `remoteApplicationEntityTitle`: the association is still accepted
  and C-STORE answered with success, so the PACS believes the data was archived. That is not "rejecting the association".
  (b) Run the SCP in Spring with dcm4che3 (`setAcceptedCallingAETitles`): easy, but the task asks for BridgeLink as the interface engine.
- **Reason:** Standard-conform rejection with the stock listener, ~40 lines of code. Risk: uses reflection on a private
  field of dcm4che2's `DcmRcv`, so it is pinned to BridgeLink 26.9.0 (the Dockerfile compiles it against the exact jars).
- **Verified:** allowed list `OTHER_PACS` → Orthanc C-ECHO fails with "DUL Association Rejected". List `ORTHANC, OTHER_PACS` → C-ECHO succeeds.

## D5: BridgeLink admin password

- **Decision:** BridgeLink refuses the default `admin/admin` (password policy). The app logs in with `BRIDGELINK_PASSWORD`
  from `.env`. On a fresh instance it logs in once with the default and sets the configured password.
- **Reason:** Fully automatic setup, no default password in use, nothing secret in the repo.

## D6: How the DMS API is used (and mocked)

- **Decision:** Per study: chunked temporary upload (`blob/chunk`) of the file → create the document with `o2m` →
  search with `srm` by Study Instance UID. Details in [docs/dms-api.md](docs/dms-api.md).
  - **Default source** `/dms/r/{repo}/source` with **configurable** category and property keys (the keys differ per repository).
  - **Chunked upload, streamed from disk:** a study file can be very large; memory use stays constant. Chunk size is configurable.
  - **Three layers against duplicates:** (1) the gateway's own database (primary, step 8), (2) a DMS search by
    Study Instance UID before creating (covers a lost local database), (3) `uniqueTag` = Study Instance UID for the
    DMS server's own duplicate recognition.
  - **`checkHash` (SHA-256)** so the DMS verifies the file arrived complete and unchanged.
- **Alternatives:** (a) An own mapping source (`POST /dms/mapping/source`) that each customer's admin maps to their
  repository: the right way for a product rolled out to many hospitals (see Part D), but it needs admin work in the
  demo system. (b) `contentUri` (the DMS downloads the file from us): needs the gateway to be reachable from the DMS,
  which is wrong for a gateway inside a hospital network.
- **Mock:** [mockoon/dms-mock.json](mockoon/dms-mock.json), generated by [mockoon/build_mock.py](mockoon/build_mock.py) so the
  shared rules are identical on every route. It also mimics the errors (401 no API key, 403 no `Origin`, 404 unknown
  repository, 400 missing field), so client bugs show up locally. It is stateless; one fixed "known" study
  exercises the "already in the DMS" path.
- **Not verified with the mock:** how the real server reacts to a repeated `uniqueTag`, and the maximum chunk size.
  To check against the demo system.
- **License:** the OpenAPI spec says it must not be passed on, so it is linked, not copied into this repository.

## D7: Ingest = disk first, then answer

- **Decision:** `POST /api/instances` streams the body to `data/tmp/<uuid>.part`, forces it to disk (fsync), reads the
  header with dcm4che, then moves the file **atomically** to `data/incoming/<StudyUID>/<SOPUID>.dcm`. Only then the
  answer is 200. Unusable data → `data/rejected/` + 400. Disk errors → 500 (BridgeLink retries).
- **Why:** "No data loss" means an acknowledgement is a promise. Before the 200, BridgeLink still owns the data
  (queue); after it, the file is complete on our disk. A leftover `.part` after a crash was never acknowledged, so it is
  deleted at startup (the sender re-sends). The SOP Instance UID as file name makes a re-delivery idempotent (same file).
- **Details:** UIDs are validated (digits and dots, ≤ 64 chars) before they are used as paths: no path traversal.
  Empty and missing tags both mean "no value" (the LIDC data has empty name/birth date/accession number).
  `InstanceMetadata.toString()` is overridden so patient data never reaches a log line. Only the header is parsed
  (`readDatasetUntilPixelData`), never the pixel data.
- **Alternatives:** parse in memory before writing (fails for large instances, data lost on crash); a database BLOB
  (bigger DB, no benefit over files for a store-and-forward buffer).

## Where I corrected the AI

Mistakes in AI-generated code that were caught by testing each step against the real containers:

1. **Empty channel scripts → every message became `"undefined"`.** The first generated channel had no
   preprocessor script, so BridgeLink forwarded 6 bytes instead of the image. Found by checking the received byte
   count and the `DICM` marker, then reading the stored message stages via the REST API. Fix: the default scripts.
2. **Extension jar in `custom-lib` was silently ignored.** BridgeLink fell back to the default configuration (only a
   TRACE log), so unknown AEs were still accepted. Found by the negative test (non-allowed AE must fail). Fix: `server-lib`.
3. **`.env` placeholders `<your-api-key>` broke `source .env`** (`<` is shell redirection). Fix: plain placeholders.
4. **`List.of(...)` can't be serialized by XStream** under Java 17+ module rules. Fix: `ArrayList`.
5. **"Queue on failure = no data loss" was only half tested.** The step-3 test stopped the receiver (connection refused).
   With the real app returning HTTP 500, every retry died with `OutOfMemoryError` (256 MB heap). The message stayed
   safe in the queue but was never delivered. Fix: 2 GB heap; re-tested, including a BridgeLink restart.
6. **Poison-message loop.** The same channel retried an invalid instance (HTTP 400) every 10 s forever, each time
   adding a copy to `rejected/`. Fix: response transformer (D3, retry rules).

Lesson: an AI-generated change only counts as done after a test against the real system, including a negative test.
