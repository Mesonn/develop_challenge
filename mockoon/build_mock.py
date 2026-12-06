"""Builds mockoon/dms-mock.json: a mock of the d.velop DMS App API (only the calls the gateway uses).

Usage:  python3 mockoon/build_mock.py      (then: docker compose restart mockoon)
The JSON is generated so that the shared rules (auth, Origin, repository) stay identical on every route.
Official API: https://help.d-velop.de/dev/documentation/dms-app

Behaves like the real API for the happy path *and* for the typical client errors, so the mock catches client bugs:
  401 without "Authorization: Bearer ...", 403 for writes without "Origin", 404 for an unknown repository,
  400 for a store request without the mandatory fields.
"""
import json, pathlib, uuid

REPO = "mock-repository"
NS = uuid.UUID("6f1c2a9e-0d1b-4c55-9a3e-000000000000")
_n = 0


def uid():
    global _n
    _n += 1
    return str(uuid.uuid5(NS, str(_n)))


JSON = [{"key": "Content-Type", "value": "application/hal+json"}]


def resp(label, status, body="", headers=None, rules=None, op="OR", default=False):
    return {
        "uuid": uid(), "body": body, "latency": 0, "statusCode": status, "label": label,
        "headers": headers if headers is not None else (JSON if body else []),
        "bodyType": "INLINE", "filePath": "", "databucketID": "", "sendFileAsBody": False,
        "rules": rules or [], "rulesOperator": op, "disableTemplating": False,
        "fallbackTo404": False, "default": default,
    }


def rule(target, modifier, value, operator, invert=False):
    return {"target": target, "modifier": modifier, "value": value, "invert": invert, "operator": operator}


def error(reason):
    return json.dumps({"reason": reason, "severity": 3})


# Rules shared by all DMS routes (first matching response wins)
NO_AUTH = resp("401 no API key", 401, error("Missing or invalid 'Authorization: Bearer <API key>' header."),
               rules=[rule("header", "Authorization", "^Bearer .+", "regex", invert=True)])
UNKNOWN_REPO = resp("404 unknown repository", 404, error("Unknown repository ID."),
                    rules=[rule("params", "repositoryId", REPO, "equals", invert=True)])
NO_ORIGIN = resp("403 write without Origin header", 403, error("Missing Origin header (CSRF protection)."),
                 rules=[rule("header", "Origin", "", "null")])


def guards(write):
    return [NO_AUTH, UNKNOWN_REPO] + ([NO_ORIGIN] if write else [])


def route(method, endpoint, doc, responses):
    # fresh uuids per route (the guard objects are shared templates)
    responses = [dict(r, uuid=uid()) for r in responses]
    return {"uuid": uid(), "type": "http", "documentation": doc, "method": method, "endpoint": endpoint,
            "responses": responses, "responseMode": None, "streamingMode": None, "streamingInterval": 0}


# The 8 DICOM fields as properties of the repository's default source.
# On a real system the keys are repository-specific IDs: read them with GET /dms/r/{repo}/source
# and configure them in the app. The mock uses readable keys.
PROPERTIES = [
    ("patient-id", "String", "Patienten-ID"),
    ("patient-name", "String", "Patientenname"),
    ("patient-birth-date", "Date", "Geburtsdatum"),
    ("study-instance-uid", "String", "Study Instance UID"),
    ("accession-number", "String", "Accession Number"),
    ("study-date", "Date", "Untersuchungsdatum"),
    ("modalities", "String", "Modalität(en)"),
    ("study-description", "String", "Studienbeschreibung"),
]
SOURCE = {
    "id": f"/dms/r/{REPO}/source",
    "displayName": "Mock patient records",
    "properties": [{"key": k, "type": t, "displayName": d} for k, t, d in PROPERTIES],
    "categories": [{"key": "dicom-study", "displayName": "DICOM-Studie"}],
}

# A study the mock pretends is already archived: lets tests exercise the "already in the DMS" branch.
KNOWN_UID = "2.25.999999999999999999999999999999"
KNOWN_DOC = "D000000042"
KNOWN_ITEM = {
    "_links": {"self": {"href": f"/dms/r/{REPO}/o2m/{KNOWN_DOC}"}},
    "id": KNOWN_DOC,
    "sourceProperties": [
        {"key": "study-instance-uid", "value": KNOWN_UID, "isMultiValue": False},
        {"key": "patient-id", "value": "MOCK-0001", "isMultiValue": False},
    ],
    "sourceCategories": ["dicom-study"],
}


def search_result(items):
    return json.dumps({"_links": {"self": {"href": f"/dms/r/{REPO}/srm?page=1"}}, "page": 1, "items": items}, indent=2)


routes = [
    route("get", "health", "Health check for the test environment",
          [resp("UP", 200, '{ "status": "UP" }', headers=[{"key": "Content-Type", "value": "application/json"}], default=True)]),

    route("get", "dms/r", "List repositories (the id is the repository ID)",
          [NO_AUTH, resp("200 repositories", 200, json.dumps({"repositories": [{"id": REPO, "name": "Mock (Patientenakte)"}]}, indent=2), default=True)]),

    route("get", "dms/r/:repositoryId/source", "Default source: categories and property keys of the repository",
          guards(False) + [resp("200 default source", 200, json.dumps(SOURCE, indent=2, ensure_ascii=False), default=True)]),

    route("post", "dms/r/:repositoryId/blob/chunk", "Temporary upload, first (or only) chunk -> 201 + Location = contentLocationUri",
          guards(True) + [resp("201 chunk stored", 201, "", headers=[
              {"key": "Location", "value": "/dms/r/{{urlParam 'repositoryId'}}/blob/chunk/{{dateFormat (now) 'yyyy-MM-dd'}}_temp_{{faker 'string.uuid'}}"}],
              default=True)]),

    route("post", "dms/r/:repositoryId/blob/chunk/:chunkId", "Temporary upload, every further chunk (POST to the Location of the first)",
          guards(True) + [resp("200 chunk appended", 200, "", default=True)]),

    route("post", "dms/r/:repositoryId/o2m", "Store a new DMS object (document) without user interaction",
          guards(True) + [
              resp("400 mandatory field missing", 400, error("10019: Missing value for a mandatory property."), rules=[
                  rule("body", "sourceId", "", "null"),
                  rule("body", "sourceCategory", "", "null"),
                  rule("body", "filename", "", "null"),
                  rule("body", "contentLocationUri", "", "null"),
                  rule("body", "sourceProperties.properties", "", "null"),
              ]),
              resp("201 document created", 201, "", headers=[
                  {"key": "Location", "value": "/dms/r/{{urlParam 'repositoryId'}}/o2m/D{{faker 'string.numeric' 9}}?sourceId=%2Fdms%2Fr%2F{{urlParam 'repositoryId'}}%2Fsource"}],
                  default=True),
          ]),

    route("get", "dms/r/:repositoryId/srm", "Search by source properties (e.g. the Study Instance UID)",
          guards(False) + [
              resp("400 sourceid missing", 400, error("Missing query parameter sourceid."), rules=[rule("query", "sourceid", "", "null")]),
              resp("200 hit: known study", 200, search_result([KNOWN_ITEM]), rules=[rule("query", "sourceproperties", KNOWN_UID.replace(".", "\\."), "regex")]),
              resp("200 no hit", 200, search_result([]), default=True),
          ]),

    route("get", "dms/r/:repositoryId/o2m/:dmsObjectId", "Details of a DMS object",
          guards(False) + [resp("200 document", 200, json.dumps({
              "_links": {"self": {"href": f"/dms/r/{REPO}/o2m/{{{{urlParam 'dmsObjectId'}}}}"}},
              "id": "{{urlParam 'dmsObjectId'}}", "sourceProperties": [], "sourceCategories": ["dicom-study"]}, indent=2), default=True)]),

    route("put", "dms/r/:repositoryId/o2m/:dmsObjectId", "Update a DMS object (e.g. new file version)",
          guards(True) + [resp("200 updated", 200, "", default=True)]),
]

env = {
    "uuid": "6f1c2a9e-0d1b-4c55-9a3e-0000000000e1",
    "lastMigration": 28,
    "name": "d.velop DMS mock",
    "endpointPrefix": "",
    "latency": 0,
    "port": 3001,
    "hostname": "",
    "routes": routes,
    "rootChildren": [{"type": "route", "uuid": r["uuid"]} for r in routes],
    "proxyMode": False, "proxyHost": "", "proxyRemovePrefix": False,
    "tlsOptions": {"enabled": False, "type": "CERT", "pfxPath": "", "certPath": "", "keyPath": "", "caPath": "", "passphrase": ""},
    "cors": True, "headers": [], "proxyReqHeaders": [], "proxyResHeaders": [], "data": [], "folders": [],
}

out = pathlib.Path(__file__).with_name("dms-mock.json")
out.write_text(json.dumps(env, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
print(f"wrote {out} ({len(routes)} routes)")
