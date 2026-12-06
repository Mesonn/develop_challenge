# DICOM → d.velop DMS Gateway

A DICOM node that archives imaging studies from a PACS in the d.velop DMS: one document per study, with the study's
metadata as DMS properties, and no duplicates when a study is delivered again. Studies arrive either because the PACS
sends them (**push**) or because the gateway asks the PACS for new studies and fetches them (**pull**).

```
                      ┌────────────── BridgeLink (Docker) ──────────────┐
Orthanc (PACS) ─────▶ │ DICOM Listener      ──▶   HTTP Sender            │ ──▶ Spring app ──REST──▶ d.velop DMS
 C-ECHO / C-STORE     │ AE DMSGATEWAY:11112       queue + retry          │     :8080           (mock: Mockoon)
      ▲               │ + calling-AE whitelist                           │      │
      │               └──────────────────────────────────────────────────┘      ├──▶ data/ (disk + H2 registry)
      │                                                                         │
      └──── pull: C-ECHO / C-FIND / C-MOVE (destination DMSGATEWAY) ────────────┘
```

| Version | Content |
|---|---|
| **0.1** | Part A, **Push**: C-ECHO and C-STORE SCP, upload to the DMS, no duplicates |
| **0.2** | Part B, **Pull**: periodic C-ECHO / C-FIND / C-MOVE; **configuration UI** that deploys the pre-built channel to the bundled BridgeLink |

Part C (optional) is not built (see [section 9](#9-what-i-would-do-next)). Part D (operations, no code) is for the interview.

## 1. Quick start (about 10 minutes)

**Needs:** Docker with Compose v2, Java 17 (on the `PATH` or in `JAVA_HOME`; Maven is not needed, the wrapper
`./mvnw` brings it), and free ports 8042, 4242, 8443, 11112, 3001, 8080. Tested on Linux (x86-64); all three images
also exist for arm64 (Apple silicon), which is not tested.

**Terminal 1** (the app runs in the foreground and shows its log here):
```bash
git clone https://github.com/Mesonn/develop_challenge.git && cd develop_challenge
cp .env.example .env              # then set BRIDGELINK_PASSWORD in .env (see below)
docker compose up -d --build      # Orthanc (PACS), BridgeLink (+ our extension), DMS mock
docker compose ps                 # wait until bridgelink shows "(healthy)"
set -a; . ./.env; set +a          # load .env into this terminal: the app needs BRIDGELINK_PASSWORD
./mvnw spring-boot:run            # the gateway app on :8080 (its DMS defaults use the mock)
```

`BRIDGELINK_PASSWORD` becomes the password of the bundled BridgeLink. Choose your own; BridgeLink requires at least 8
characters with a lower-case and an upper-case letter, a digit and a special character such as `!`, `#`, `@` or `_`
(`-` and `.` do not count). If it does not, the deploy says which rule is broken. All other values in `.env` already work with
the local test environment. The commands in the rest of this section go into a **second terminal** in the same folder.

Open **http://localhost:8080** and click **Deploy saved channel**. The app ships the pre-built BridgeLink channel
and deploys it: it replaces BridgeLink's default password `admin/admin` by yours (first start only), registers our
calling-AE whitelist extension, sets the allowed senders, imports the channel with your AE title, port and ingest URL,
deploys it and checks that it runs. The page then shows `Deploy: Channel STARTED: AE DMSGATEWAY on port 11112, ...`
(about 2 s). Deploying again is safe; BridgeLink starts the channel by itself after a restart. The same without the
UI: `./scripts/setup-bridgelink.sh` (identical calls, prints `ok: ...` per step).

![Configuration page](docs/settings-page.png)

**Test data** (public, anonymized [LIDC-IDRI](https://www.cancerimagingarchive.net/collection/lidc-idri/), ~90 MB):
```bash
./scripts/download-testdata.sh    # into ./testdata (gitignored)
./scripts/load-testdata.sh        # into Orthanc: "uploaded 136 instances" (2 patients, 3 studies)
```

**Send a study** (Orthanc knows the gateway as modality `gateway`):
```bash
curl -s -X POST localhost:8042/modalities/gateway/echo -d '{}'        # C-ECHO, answer: {}
CT=$(curl -s -X POST localhost:8042/tools/find -d '{"Level":"Study","Query":{"PatientID":"LIDC-IDRI-0001","ModalitiesInStudy":"CT"}}' | tr -d '[]" \n')
curl -s -X POST localhost:8042/modalities/gateway/store -d "$CT"       # C-STORE: "InstancesCount" : 133
```

**What you should see** in the app log: 133 × `Received Instance[...]`, then about 60 s after the last image
```
Uploading Study[study=1.3.6...630178, instances=133, modalities=[CT]] (34678 KB) to the DMS as 1.3.6...630178.zip
Archived study 1.3.6...630178 as DMS document D152409026 (133 instances)
```
and `data/incoming/` is empty again. **Send the same study again:** 133 × `Skipped Instance[...]: already in the DMS`,
no call to the DMS.

**Pull (Part B):** on the page, tick **Pull enabled**, set the interval to `1m` and click **Save** (or click **Pull
now** for one round, also when pull is off). **Test PACS (C-ECHO)** checks the connection first. Each round logs one
summary line, and the page shows the last one. The CT study you sent above is skipped; the two X-ray studies are
fetched:
```
Pull: C-MOVE study 1.3.6...335511 (2 instances in the PACS, 0 already archived) to DMSGATEWAY
Pull: C-MOVE study 1.3.6...626851 (1 instances in the PACS, 0 already archived) to DMSGATEWAY
Pull from ORTHANC@localhost:4242: 3 studies found, 2 moved, 1 already archived, 0 in progress, 0 failed
```
followed by the same `Uploading` / `Archived` lines as above. From then on every round says `0 moved, 3 already
archived` and causes no DMS call. A study whose images are still waiting for their quiet period counts as
`in progress`. With Orthanc stopped (`docker compose stop orthanc`) a round logs `No association with
ORTHANC@localhost:4242 ... Connection refused` and the next one works again.

**Negative test (AE whitelist):** on the page set the allowed calling AE titles to `OTHER_PACS` and click **Save and
deploy to BridgeLink**; the C-ECHO above now fails (`Error in the network protocol` = association rejected). Set
`ORTHANC` again and deploy. Invalid input (port `99999`, an AE title longer than 16 characters, a URL with spaces) is
shown on the page and neither saved nor deployed.

**Stop and reset:** `Ctrl+C` stops the app, `docker compose down` the containers (their data stays). Back to zero
(test environment only): `docker compose down -v && rm -rf data`. This empties Orthanc, BridgeLink and the app's
folder (received files, archive registry, saved settings). The next **Deploy** sets up the new BridgeLink again.

**If something goes wrong:**

| You see | Meaning and fix |
|---|---|
| `BRIDGELINK_PASSWORD is not set` | the app was started without `.env`: stop it, `set -a; . ./.env; set +a`, start again |
| `BridgeLink not reachable at https://localhost:8443` | BridgeLink is not up yet: wait for `(healthy)` in `docker compose ps` |
| `Login ... failed ... Wrong BRIDGELINK_USERNAME or BRIDGELINK_PASSWORD?` | BridgeLink keeps the password of its first deploy: use that one again, or reset with `docker compose down -v` |
| `Channel deployed but its state is ..., not STARTED` | the DICOM port is taken, or not the one published in `docker-compose.yml` (11112) |
| C-ECHO from Orthanc: `Error in the network protocol` | the association was rejected: channel not deployed, or `ORTHANC` not among the allowed calling AE titles |
| Images received, but no `Archived study` line | normal for 60 s (quiet period); after that the app log names the DMS error, the files stay in `data/incoming/` |

## 2. How it works

1. **DICOM in (BridgeLink).** The channel [bridgelink/channel](bridgelink/channel/dicom-gateway-listener.xml) is a DICOM
   Listener (C-ECHO and C-STORE SCP). Our small BridgeLink extension
   ([bridgelink/extension](bridgelink/extension/src/io/github/mesonn/bridgelink/AllowedCallingAeDicomConfiguration.java))
   rejects associations from calling AE titles that are not on the allowed list, before any data is received.
2. **Hand-over (HTTP).** For each instance, BridgeLink POSTs the unchanged DICOM file to `POST /api/instances`. If the
   app is down or answers 5xx, BridgeLink keeps the message in its queue and retries; a 400 (not DICOM) is not retried.
3. **Ingest (app).** The file is written to disk and synced (fsync), its header is read, and it is moved atomically
   to `data/incoming/<StudyUID>/<SOPUID>.dcm`. Only then does the app answer 200, so an acknowledged image is
   never lost. An image that is already in the DMS is answered with 200 and dropped.
4. **Study complete.** DICOM has no "end of study" message. A study counts as complete when no image has arrived
   for 60 s (quiet period, like Orthanc's `StableAge`).
5. **Archive.** The study is streamed into a ZIP (SHA-256 computed on the way), uploaded in 5 MB chunks, and the
   document is created with 8 properties. Only after the DMS answers **201 Created** is it recorded in the archive
   registry and are the received files deleted. If anything fails, the files stay and the whole study is tried
   again after the next quiet period.

**Pull (Part B)** reuses all of this. Every `gateway.pull.interval` the
[StudyPuller](src/main/java/io/github/mesonn/dicomgateway/pull/StudyPuller.java) sends a C-ECHO, then a C-FIND (Study
Root, level STUDY, study date range, optional modality filter; it asks for no patient data) and then a C-MOVE for
each study the DMS does not have completely, with our own AE title `DMSGATEWAY` as destination. The PACS sends the
images to the BridgeLink listener, so they take exactly steps 1 to 5. A study is skipped if the archive registry has
at least as many of its instances as the PACS reports (*Number of Study Related Instances*), or if its images are still
waiting for the quiet period. If the PACS has more (late images), the study is fetched again and only the new images
are archived, as a supplement document. Details: [DECISIONS.md, D11](DECISIONS.md#d11-pull--c-move-to-our-own-ae-already-archived-decided-by-instance-counts).

**Configuration UI and deploy (the pre-built BridgeLink scenario).** The channel ships inside the app: Maven copies
[bridgelink/channel/dicom-gateway-listener.xml](bridgelink/channel/dicom-gateway-listener.xml) into the jar. The
deploy button fills in the settings from the page and sends everything to BridgeLink's REST API
([BridgeLinkClient](src/main/java/io/github/mesonn/dicomgateway/bridgelink/BridgeLinkClient.java)): the same calls as
`scripts/setup-bridgelink.sh`, which stays as the by-hand way. Details:
[DECISIONS.md, D12](DECISIONS.md#d12-configuration-ui--the-app-deploys-the-channel-it-ships-settings-in-a-properties-file).

DMS properties (empty values are left out; all keys are configurable):

| Property | DICOM source |
|---|---|
| Patient ID | (0010,0020) |
| Patient name | (0010,0010), `Müller^Anna` → `Müller, Anna` |
| Birth date | (0010,0030), as `YYYY-MM-DD` |
| Study Instance UID | (0020,000D) |
| Accession number | (0008,0050) |
| Study date | (0008,0020), as `YYYY-MM-DD` |
| Modalities | all (0008,0060) values of the study, e.g. `CT`, `SR` |
| Study description | (0008,1030) |

## 3. Document unit: one ZIP per study

**One DMS document per study.** Its file is a ZIP with every image unchanged (`<SeriesUID>/<SOPUID>.dcm`).

- **Users navigate patient and case files.** A study is one examination: one order, one accession number, one report.
  That is the unit a doctor looks for in a patient's file. Most of the required fields are study-level (Study UID,
  accession number, study date, description, modalities). Patient ID and accession number let the DMS place the
  document in the patient file and the case file.
- **A CT can have thousands of instances.** One document per instance would put thousands of documents into one
  patient file, which nobody can navigate, and would quickly hit the DMS's limit for new documents per minute. One
  document per series still splits one examination, and none of the required fields is series-level.
- **Size is no problem.** The ZIP is streamed from disk to disk and uploaded in chunks, so memory use does not depend
  on the study size. Deflate halves CT data (measured: 68.6 MB → 34.7 MB). The images stay byte-identical, so they
  can be loaded back into any PACS.
- **Late images** (a study gets new images after it was archived) become a supplement document `<StudyUID>_part2.zip`
  with the same properties, so a search by Study UID finds every part. A new version of the first document would
  mean downloading the whole study again to add one image.

Details and alternatives: [DECISIONS.md, D8](DECISIONS.md#d8-document-unit--one-zip-per-study-complete-after-a-quiet-period).

## 4. No duplicates

The app keeps a registry of every image it has archived (H2 database file `data/registry/`, keyed by SOP Instance UID,
which DICOM defines as unique per image). It is written after the DMS confirmed the document.

- A re-delivered image is answered with 200 and dropped: re-sending a whole study causes **no** DMS call.
- Files of images that are already archived (e.g. after a crash at the wrong moment) are deleted, not uploaded again.
- `uniqueTag` (d.3's own duplicate recognition) is a hash of the document's SOP UIDs: same images, same tag.

Details and the one known gap: [DECISIONS.md, D10](DECISIONS.md#d10-no-duplicates--a-registry-of-archived-instances-keyed-by-sop-instance-uid).

## 5. Configuration

**In the UI** (http://localhost:8080): the channel (our AE title, DICOM port, allowed calling AE titles, ingest URL)
and the pull. **Save** writes them to `data/settings.properties` (keys as in application.yml, readable and editable);
from then on that file wins over the environment variables below, which only give the first defaults. Delete the file
to go back to them. Pull settings apply in the next round, channel settings with **Save and deploy**. The values are
checked with the same rules as at startup.

**Environment variables** (defaults in [application.yml](src/main/resources/application.yml)) for everything else,
and the first defaults of the UI settings. The defaults work with the DMS mock. To use your `.env` in a terminal:
`set -a; . ./.env; set +a` (on Ubuntu: `source env.sh`, which also switches to Java 17).

| Variable | Default | Meaning |
|---|---|---|
| `DMS_BASE_URL` | `http://localhost:3001` (mock) | DMS base URL, without `/dms` |
| `DMS_API_KEY` | `mock-api-key` | API key (sent as `Authorization: Bearer`; never logged) |
| `DMS_REPOSITORY_ID` | `mock-repository` | repository ID (`GET /dms/r` lists them) |
| `DMS_CATEGORY`, `DMS_KEY_*` | the mock's keys | category and the 8 property keys of your repository (`GET /dms/r/{repo}/source`, see [docs/dms-api.md](docs/dms-api.md)) |
| `GATEWAY_DATA_DIR` | `./data` | received files and the registry (H2 needs `./` or an absolute path) |
| `GATEWAY_STUDY_QUIETPERIOD` | `60s` | a study is complete after this long without a new image (`10s` for quick tests) |

Pull (Part B), the first defaults of the UI's pull settings; every variable is optional:

| Variable | Default | Meaning |
|---|---|---|
| `GATEWAY_PULL_ENABLED` | `false` | pull at all |
| `GATEWAY_PULL_INTERVAL` | `5m` | time between two rounds (at least `10s`) |
| `GATEWAY_PULL_PACS_AETITLE`, `_HOST`, `_PORT` | `ORTHANC`, `localhost`, `4242` | the PACS to query |
| `GATEWAY_PULL_STUDYDATEFROM`, `_STUDYDATETO` | `2000-01-01`, empty | study date range, `YYYY-MM-DD`, empty = open (the test data is from 2000-01-01) |
| `GATEWAY_PULL_MODALITIES` | empty = all | e.g. `CT,DX` (one C-FIND per modality) |

Invalid values (end before start, AE title longer than 16 characters, `ct` instead of `CT`) stop the start with a
message naming the setting.

BridgeLink admin API, used by the deploy button and the script (only from the environment, never shown or saved):

| Variable | Default | Meaning |
|---|---|---|
| `BRIDGELINK_URL`, `BRIDGELINK_USERNAME` | `https://localhost:8443`, `admin` | admin API; its self-signed certificate is accepted (`GATEWAY_BRIDGELINK_TRUSTSELFSIGNEDCERTIFICATE=false` for a real one) |
| `BRIDGELINK_PASSWORD` | (required for deploy) | on a new BridgeLink the default `admin/admin` is replaced by it |

First defaults of the channel settings, and the settings of `scripts/setup-bridgelink.sh`:

| Variable | Default | Meaning |
|---|---|---|
| `GATEWAY_ALLOWED_AE_TITLES` | `ORTHANC` | comma-separated calling AE titles that may send to us |
| `GATEWAY_AE_TITLE`, `GATEWAY_DICOM_PORT` | `DMSGATEWAY`, `11112` | our AE title and DICOM port. The pull uses the same AE title as calling AE and C-MOVE destination (the PACS must know it with host and port) |
| `GATEWAY_INGEST_URL` | `http://host.docker.internal:8080/api/instances` | where the channel sends each image |

## 6. Test environment

Everything except the app runs in Docker (`docker compose up -d`):

| Service | Role | Address |
|---|---|---|
| **Orthanc** | Test PACS, AE `ORTHANC` | Web UI http://localhost:8042, DICOM port 4242 |
| **BridgeLink** 26.9.0 | Integration engine that runs our DICOM listener channel, AE `DMSGATEWAY` | Admin API https://localhost:8443, DICOM port 11112 |
| **Mockoon** | Mock of the d.velop DMS API ([mockoon/dms-mock.json](mockoon/dms-mock.json)) | http://localhost:3001 |

The DMS mock answers the calls the gateway uses (chunk upload, create document, search) for repository
`mock-repository` with any API key, plus the typical errors (401, 403, 404, 400). See
[docs/dms-api.md](docs/dms-api.md) for the API calls and a curl walkthrough. What the mock received:
`docker compose logs mockoon` (one JSON line per request).

Orthanc is configured in [docker-compose.yml](docker-compose.yml): it knows our node as modality `gateway`
(`DMSGATEWAY` at `bridgelink:11112`, the target of C-STORE and C-MOVE) and answers C-ECHO, C-FIND and C-MOVE from
any calling AE. The test data is a public, anonymized subset of LIDC-IDRI: patient 0001 with a CT study (133
instances) and an X-ray study (DX, 2), patient 0002 with an X-ray study (DX, 1). The anonymization sets every Study
Date to `20000101` and leaves the Accession Number empty (so that property is left out).

**Unit tests:** `./mvnw test` (89 tests, no Docker needed; one reads a real LIDC file and is skipped until the test
data is downloaded). They cover ingest, the quiet period, packing, every header
and byte of the DMS calls (`MockRestServiceServer`), the "delete only after 201" rule, the duplicate checks
(registry against a real in-memory H2), the pull decisions, and the DICOM queries against a fake PACS (a real dcm4che
SCP on a local port: query level, date range, modality filter, move destination, rejected association), every call of
the BridgeLink deploy (first-start password change, password rejected by BridgeLink's policy, wrong password, channel
not started), and the settings page
(save, deploy, invalid input).

## 7. Design decisions

All decisions with reasons and rejected alternatives are in [DECISIONS.md](DECISIONS.md): why BridgeLink forwards over
HTTP (D3), the AE whitelist as an extension (D4), how the DMS API is used (D6), "disk first, then answer" (D7),
the document unit (D8), "all or nothing" uploads (D9), duplicate prevention (D10), the pull (D11) and the
configuration UI with the deploy button (D12).

## 8. Known limitations

- **Crash in the milliseconds between the DMS's 201 and the registry write** → the study is uploaded again after the
  restart. A fix is designed (D10).
- **The ingest endpoint and the configuration page have no authentication** (and the page no CSRF protection). They
  are meant for BridgeLink and an admin on the same host; in production: bind to the internal network, add a login
  (Spring Security / the customer's SSO) and a shared secret for the ingest.
- **BridgeLink's self-signed certificate is accepted** (like `curl -k`), fine for the bundled local instance; a real
  certificate: `GATEWAY_BRIDGELINK_TRUSTSELFSIGNEDCERTIFICATE=false`. The deploy replaces BridgeLink's whole
  configuration map, which assumes BridgeLink is dedicated to the gateway.
- **Rejected associations are not logged on our side** (the sender sees the reject). An audit log line would help
  operations.
- **Throughput ~3 images/s through BridgeLink**, because it stores every message in its embedded Derby database.
  Production: BridgeLink on PostgreSQL with message pruning.
- **One gateway per data folder** (H2 is a local file). Several instances would share a PostgreSQL registry.
- **The DMS's reaction to a duplicate `uniqueTag`** could not be tested (the mock accepts everything).
- **Corrections in the PACS are not passed on** (e.g. a study moved to another patient, a patient merge): an image
  that was already archived is dropped even if its patient data changed.
- **The pull date range is absolute.** Every round queries the whole range; in production set a recent start date
  (a relative window like "last 7 days" is not built).

## 9. What I would do next

- **Part C (optional, not built):** Storage Commitment as SCP. The gateway knows the exact moment a study is safe
  (the DMS's 201), so it could confirm it to the PACS, which may then delete its copy. C-GET would be the other
  option (images on the same association, easier through firewalls).
- **Operations:** health and metrics endpoints (Spring Actuator): studies waiting, failed uploads, age of the oldest
  file in `data/incoming/`, last pull round; an alert when a study stays too long.
- **Security:** login (the customer's SSO) and CSRF protection for the page, a shared secret on the ingest, DICOM TLS.
- **Pull:** a relative date window ("last 7 days") instead of the absolute range; limits for very large PACS.
- **No duplicates, last gap:** write a "pending" row before the upload and, after a crash, adopt the document the DMS
  already has instead of uploading again ([D10](DECISIONS.md#d10-no-duplicates--a-registry-of-archived-instances-keyed-by-sop-instance-uid)).
- **Real DMS:** check the reaction to a repeated `uniqueTag` and the maximum chunk size against the d.velop test
  system; for many customers, an own mapping source that each admin maps to their repository (D6).

## 10. AI-assisted development

This project was built with Claude Code as a pair programmer. Every step was tested against the real containers,
including negative tests, before it was committed. The mistakes found that way are listed in
[DECISIONS.md](DECISIONS.md#where-i-corrected-the-ai).
