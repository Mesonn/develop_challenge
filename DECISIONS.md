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
  from `.env`. On a fresh instance it logs in once with the default and sets the configured password. A password
  that breaks the policy is answered with **200** (not an error) and the broken rules as a list
  (`Password must contain 1 uppercase letter(s)`); the app and the script show that list. Measured: `-` and `.` do
  not count as special characters, `! # @ _` do; a lower-case letter is required too.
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

## D8: Document unit = one ZIP per study, complete after a quiet period

- **Decision:** One DMS document per **study**. Its file is a ZIP with every instance **unchanged**
  (`<SeriesUID>/<SOPUID>.dcm`); its properties are the 8 archive fields, merged from all instances (each field takes the
  first value present, modalities = all modalities of the study). A study counts as complete when no new instance has
  arrived for `gateway.study.quiet-period` (default 60 s, the same idea and default as Orthanc's `StableAge`).
- **Why a study:** one examination = one order = one accession number = one report. Doctors, the archive and the
  required fields themselves are study-level (Study UID, accession number, study date, description, modalities).
  *Per instance* would create hundreds to thousands of DMS documents per CT (unusable, and the cloud allows 1600 new
  documents per minute). *Per series* still splits one examination and has no required series-level field.
- **Why a ZIP:** a DMS document holds one file. The DICOM files stay byte-identical, so they can be loaded back into any
  PACS or viewer. Deflate halves CT data (measured: 68.6 MB → 34.7 MB). Possible improvement: add a DICOMDIR so
  viewers can open the ZIP directly.
- **Why a quiet period:** C-STORE has no "study finished" signal. Alternatives: (a) Storage Commitment: not every
  sender uses it, and it confirms storage, not completeness. (b) Expected count from C-FIND
  (`NumberOfStudyRelatedInstances`): only possible for Pull; could be added there later. (c) End of the association:
  a sender may split a study over several associations or send several studies in one.
- **State lives on disk only:** the tracker's map is just a timer per study. After a restart it is rebuilt from the
  folders in `incoming/` and waits one full quiet period (BridgeLink's queue may still deliver). The archive fields are
  read again from the headers when packing (133 instances: 1.3 s), so no database is needed for this step.
- **Concurrency:** the file is stored *before* the timer is touched, and the hand-over removes a study only if its
  timer did not change (compare-and-remove). An instance that arrives while a study is packed starts a new round;
  after the upload only the files that are in the ZIP will be deleted.
- **Late instances and re-sent studies:** see D10 (registry of archived instances, supplement documents).
- **Measured:** after a restart both waiting studies were packed 60.6 s later. The CT study (133 instances) sent over
  32 s was packed **once**, 64 s after its **last** instance; all 133 files in the ZIP are byte-identical.

## D9: Upload = all or nothing, files deleted only after "201 Created"

- **Decision:** [StudyArchiver](src/main/java/io/github/mesonn/dicomgateway/study/StudyArchiver.java) packs the study, the
  [DmsClient](src/main/java/io/github/mesonn/dicomgateway/dms/DmsClient.java) uploads the ZIP in chunks (default 5 MB) and creates
  the document. Only after the DMS answered **201** are exactly the files in the ZIP deleted (a file that arrived
  meanwhile stays for the next round). Any failure (DMS down, timeout, 4xx, 5xx, 429) → exception → files stay → the
  whole study is tried again after the next quiet period.
- **No retry loop inside the client.** One retry mechanism (the tracker's) instead of two: simpler and every failure
  path is the same. A broken chunk sequence is restarted from the first chunk anyway (API rule).
  Risk: the DMS creates the document but the answer is lost → the retry creates it again. See D10, "known gap".
- **Configuration errors are retried too** (e.g. 404 wrong repository): the data stays safe until an admin fixes the
  configuration, with one clear ERROR line per attempt, e.g.
  `DMS answered 404 to POST /dms/r/wrong-repo/blob/chunk/: Unknown repository ID.` (the stack trace only at DEBUG).
- **HTTP client:** Spring `RestClient` on Java's own `HttpClient` (no extra dependency), forced to HTTP/1.1, timeouts
  10 s connect / 2 min read. The API key is a default header; `DmsProperties.toString()` hides it.
- **Field mapping:** fields without a value are left out (not sent empty). Dates as `YYYY-MM-DD`. The DICOM name
  `Müller^Anna` becomes `Müller, Anna`. All keys (category + 8 properties) are configurable (`DMS_CATEGORY`,
  `DMS_KEY_*`), because every repository has its own.
- **Measured against the mock:** CT study (34.7 MB ZIP) = 1 + 6 chunks + 1 document, all accepted (no 401/403/400).
  DMS stopped → 2 failed attempts, files kept → DMS started → archived 3 s later, files deleted.

## D10: No duplicates = a registry of archived instances, keyed by SOP Instance UID

- **Decision:** the table `archived_instance` (SOP Instance UID → Study UID, DMS document ID, time) in an H2 database
  file (`data/registry/`), via
  [ArchiveRegistry](src/main/java/io/github/mesonn/dicomgateway/registry/ArchiveRegistry.java). It is written right after
  the DMS answered 201, in one transaction per document, and **before** the files are deleted.
- **Why the SOP Instance UID:** the task says "the same image data". DICOM gives every image a worldwide unique UID, and
  a changed image must get a new one. So "same SOP UID" = "same image", without comparing bytes.
- **Three checks:**
  1. **At ingest:** a known SOP UID is answered with 200 `"outcome":"ALREADY_ARCHIVED"` and not stored (200, so
     BridgeLink does not retry). A re-delivered study costs no DMS call at all.
  2. **Before packing:** files whose SOP UID is already known are deleted instead of uploaded. They exist after a crash
     between the registry write and the file deletion, or if an instance is re-delivered at the very moment its study is
     archived.
  3. **`uniqueTag`** (d.3's own duplicate recognition) = SHA-256 of the sorted SOP UIDs: same images → same tag.
- **Late instances** (a study gets new images after it was archived) → a **supplement document**
  `<StudyUID>_part2.zip` with only the new images and the same 8 properties. A search by Study UID finds every part.
  Rejected alternative: a new version of the first document (`PUT /o2m/{id}`). It keeps "one document per study",
  but adding one image would mean downloading the whole study (GBs for a CT), re-zipping and uploading it again.
- **Why H2 + Spring Data JPA:** both were already in the project. H2 is embedded (a file, no server), survives
  restarts and has transactions. `ddl-auto: update` creates the table; with later schema changes this becomes a
  Flyway migration. Writes use `saveAll` (merge), so recording the same instance twice does not fail.
- **Known gap:** if the process dies in the milliseconds between the DMS's 201 and the registry commit, the study is
  uploaded again after the restart. `uniqueTag` lets d.3 recognize that copy (not testable with the mock). Planned
  fix: write a "pending" row before the upload; when a pending study is retried, search the DMS by Study UID
  (`DmsClient.findDocument` exists) and adopt the document instead of uploading again. The same applies if the
  registry file is lost: back it up together with the data folder.
- **Measured against the mock:** DX sent twice → 1 document; on the 2nd delivery 0 DMS calls. CT sent as 100 + 33
  images → `<uid>.zip` (100) + `<uid>_part2.zip` (33). The whole CT (133) sent again → 133 × "Skipped", 0 DMS calls.
  After an app restart the DX was still skipped. Mutation test: removing check 1 or 2 makes the tests fail.

## D11: Pull = C-MOVE to our own AE, "already archived" decided by instance counts

- **Decision:** [StudyPuller](src/main/java/io/github/mesonn/dicomgateway/pull/StudyPuller.java) runs a round every
  `gateway.pull.interval`: C-ECHO → C-FIND (Study Root, level STUDY, study date range, modality filter) → C-MOVE of
  every study the DMS does not have completely, with **our own AE title** (`DMSGATEWAY`, the BridgeLink listener) as
  move destination. The images then take exactly the Part A path (listener → ingest → quiet period → DMS), so the
  pull adds no second upload path. The DICOM client is
  [PacsClient](src/main/java/io/github/mesonn/dicomgateway/pull/PacsClient.java) (dcm4che-net, the SCU side in Java;
  BridgeLink stays the SCP).
- **"Already transferred studies are not fetched again":** the C-FIND asks for *Number of Study Related Instances*.
  If the registry (D10) has at least that many instances of the study, it is skipped. If the PACS has more (late
  images), the study is moved again: the ingest drops the known instances, only the new ones become a supplement
  document. A study whose images are still waiting for their quiet period (or a DMS retry) is skipped too. A PACS that
  does not report a count: skipped once anything of the study is archived. Push and pull share the registry, so a
  study that was pushed is not pulled.
- **Why C-MOVE and not C-GET:** the task asks for C-MOVE, and it reuses the listener (C-GET would need a second
  receiving path inside the app). Cost: the PACS must know our AE title with host and port (Orthanc:
  `DicomModalities`).
- **One association per operation** (echo, each find, each move): every operation starts clean, a broken association
  never affects the next one. Timeouts: connect 5 s, association 10 s, C-FIND response 60 s, C-MOVE 5 min between two
  responses.
- **Modality filter = one C-FIND per modality**, merged by Study UID. A multi-valued `ModalitiesInStudy` (`CT\MR`)
  is not supported by every PACS; one value per query is.
- **No patient data in the query:** the C-FIND asks only for Study UID, study date, modalities and instance count. So
  patient names cannot end up in our logs.
- **Interval check instead of a fixed schedule:** a 5 s tick starts a round when `interval` has passed. A changed
  interval or "enabled" from the UI (step 11) applies without a restart. Spring's scheduler gets 2 threads, so a C-MOVE
  that runs for minutes does not hold up the archiving.
- **Pull is off by default:** a push-only setup never queries the PACS; `GATEWAY_PULL_ENABLED=true` or the UI turns
  it on. Invalid settings (end date before start date, AE title longer than 16, lower-case modality) stop the start.
- **Limitation:** the date range is absolute. Every round asks for the whole range, so in production the start date
  should be recent (or a relative window "last N days", not built). A study moved again before BridgeLink delivered it
  (interval shorter than the transfer) only costs traffic: the ingest makes re-deliveries harmless.
- **Measured against Orthanc:** 3 studies, 2 of them pushed earlier → round 1 moved only the third (archived 13 s
  later), round 2 moved nothing (0 DMS calls). One image added to the CT in Orthanc (134 vs. 133 archived) → the CT
  was moved again (134 images in 31 s), 133 were skipped at ingest, the new one became `_part2.zip`. Orthanc stopped →
  one warning line, the next round worked again. Date from 2001-01-01 → 0 studies; modality DX → 2 studies; end date
  before start date → the app does not start. Tests use a fake PACS (a real dcm4che SCP on a local port); breaking
  the move destination or the date filter makes them fail.

## D12: Configuration UI = the app deploys the channel it ships; settings in a properties file

- **The requirement:** "an application that contains a pre-built BridgeLink scenario, which can be configured via
  its UI and deployed onto a BridgeLink shipped with it". So: the channel XML is **inside the jar** (Maven copies
  `bridgelink/channel/*.xml`; one file, also used by the script), the page at `/` edits its values, and **Deploy**
  sends it to the bundled BridgeLink (docker compose).
- **Deploy = the setup script in Java**
  ([BridgeLinkClient](src/main/java/io/github/mesonn/dicomgateway/bridgelink/BridgeLinkClient.java)): login (on a
  brand-new BridgeLink: admin/admin → our password), register the whitelist extension, set the allowed AEs in the
  configuration map, import the filled template (`override=true`, fixed channel ID → replaces, never duplicates),
  deploy, check `STARTED`. Every step checks its HTTP status and fails with the step's name and a hint. The script
  stays as the by-hand and debugging path; both use the same calls.
- **UI technology:** Thymeleaf, plain HTML forms, no JavaScript (post/redirect/get, so a reload never re-submits).
  Enough for an admin page, nothing to build, and it ships in the same jar.
- **Where settings live:** `data/settings.properties`, written by the UI (temp file + atomic rename). Once saved, it
  wins over environment variables and application.yml, which only give the first defaults; delete it to go back.
  Rejected: (a) environment-variables-win, which makes the UI lie after a restart; (b) a database table, which
  cannot be read or fixed by hand; (c) JSON via Jackson, which would serialize the validation helpers. The file is
  read with **Spring's own binder and validator**, so the UI, the file and the startup accept exactly the same values
  (port range, AE title rules, date order, URL). A key missing in a hand-edited file keeps its default; an invalid
  file stops the start with the problems listed.
- **One AE title:** the page has one field "our AE title"; it is the listener's AE and the C-MOVE destination, so
  they cannot drift apart.
- **Pull settings apply at once** (the puller reads them every 5 s), channel settings with "Save and deploy".
  "Pull now" runs one round even when the periodic pull is off; "Test PACS" sends a C-ECHO.
- **Secrets stay out of the UI:** the BridgeLink password comes only from the environment, is never shown, saved or
  logged (`BridgeLinkProperties.toString()` masks it; a test checks that a wrong password does not appear in the error).
- **TLS:** BridgeLink creates a self-signed certificate for `CN=mirth-connect`. The client accepts it like `curl -k`,
  only with `gateway.bridgelink.trust-self-signed-certificate=true` (default for the bundled instance).
- **Measured:** BridgeLink volume deleted → one click on Deploy → password replaced, channel `STARTED` in 2.3 s;
  Orthanc's C-ECHO 500 before, 200 after. Allowed AEs `OTHER_PACS` + deploy → Orthanc rejected; `ORTHANC` + deploy →
  accepted. Invalid input → problems on the page, nothing saved or deployed. BridgeLink stopped → "not reachable ...
  Is it up and healthy?". Wrong password (second instance) → "Wrong BRIDGELINK_USERNAME or BRIDGELINK_PASSWORD?",
  password 0 times in the log. App restart → "Settings from data/settings.properties". BridgeLink restart → channel
  running again by itself.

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
7. **Test helper wrote the same SOP Instance UID into every file's meta header.** Harmless with one instance per
   test, wrong as soon as a test builds a whole study. Found when reviewing the helper before writing the step-6
   tests. Fix: the meta header takes the UIDs from the dataset.
8. **A failed upload logged a full stack trace on every retry.** Found in the failure test with the DMS stopped: a long
   outage would write a stack trace every minute and bury everything else. Fix: one ERROR line per attempt with the
   reason, the stack trace only at DEBUG.
9. **`uniqueTag` = Study UID (step 7) would have blocked late instances.** The API describes `uniqueTag` as d.3's
   duplicate recognition, so a supplement document with the same Study UID could have been rejected as a duplicate.
   Found when reading the spec for step 8. Fix: a hash of the document's SOP UIDs.
10. **The first step-8 plan missed a crash case.** If the app dies after the registry write but before the files are
    deleted, the restarted app would have uploaded those images again as a "supplement". Found while designing, before
    writing code. Fix: check 2 (files of already archived instances are deleted, not uploaded).
11. **`setup-bridgelink.sh` let `.env` overwrite the command line.** `VAR=value ./scripts/setup-bridgelink.sh` was
    silently ignored for every variable that is also in `.env`. Found because the "wrong password" test succeeded.
    Fix: `.env` only fills in variables the environment does not set (the docker compose rule).
12. **The same `.env.example` trap a second time.** The first draft of the pull variables had a note after `=`
    (`GATEWAY_PULL_MODALITIES=   (empty = all; e.g. CT,DX)`), which breaks `source .env` once uncommented (see 3).
    Caught before the commit by sourcing the uncommented file. Fix: the note is on its own comment line.
13. **The first click on any button of the page ended in a 404.** All tests were green (MockMvc has no Tomcat). The
    end-to-end test with curl following the redirect showed it: Tomcat put the new session ID into the redirect URL
    (`/;jsessionid=...`), which Spring answers with 404. Fix: `server.servlet.session.tracking-modes: cookie`.
14. **The generated page layout was broken** (every field with a hint wrapped into a narrow second row), invisible to
    the tests. Found with a headless Firefox screenshot. Fix: label text and hint in one grid cell.
15. **The page showed the absolute path of the settings file**, which contains the local user name and would have
    gone into the public screenshot in the README. Fix: the path as configured (`data/settings.properties`).
16. **The README's password rule was incomplete, and the error useless.** The fresh-clone test with the unchanged
    `.env.example` placeholder gave `step 'replace the default password' failed: HTTP 200, expected 204`. BridgeLink
    answers a rejected password with 200 and its rules; it also requires a lower-case letter and does not count `-`
    as special (measured with deliberately short passwords, so nothing was changed). Fix: the deploy and the script
    show BridgeLink's rules; README and `.env.example` give the real policy.

Lesson: an AI-generated change only counts as done after a test against the real system, including a negative test.
