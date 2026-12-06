#!/usr/bin/env bash
# Sets up the bundled BridgeLink for the gateway, via its REST API:
#   1. log in (on a brand-new BridgeLink: replace the default password admin/admin first)
#   2. register our calling-AE whitelist extension
#   3. set the allowed calling AE titles
#   4. fill the channel template, import it and deploy it
# Safe to run again: every call replaces the previous state.
#
# Reads BRIDGELINK_URL, BRIDGELINK_USERNAME, BRIDGELINK_PASSWORD from .env. Optional:
#   GATEWAY_ALLOWED_AE_TITLES  comma-separated AEs that may send to us   (default ORTHANC)
#   GATEWAY_AE_TITLE           our own AE title                          (default DMSGATEWAY)
#   GATEWAY_DICOM_PORT         DICOM port of the listener                (default 11112)
#   GATEWAY_INGEST_URL         where the channel forwards each instance  (default: the app on the Docker host)
set -euo pipefail
cd "$(dirname "$0")/.."
# .env only fills in what the environment does not set, so `VAR=value ./scripts/setup-bridgelink.sh` wins (as in
# docker compose). .env is read by the shell, exactly like `source env.sh` does.
for key in BRIDGELINK_URL BRIDGELINK_USERNAME BRIDGELINK_PASSWORD \
           GATEWAY_ALLOWED_AE_TITLES GATEWAY_AE_TITLE GATEWAY_DICOM_PORT GATEWAY_INGEST_URL; do
    if [ -f .env ] && [ -z "${!key+set}" ]; then
        value=$(set -a; . ./.env; printf '%s' "${!key-}")
        if [ -n "$value" ]; then export "$key=$value"; fi
    fi
done

BL="${BRIDGELINK_URL:-https://localhost:8443}/api"
USERNAME="${BRIDGELINK_USERNAME:-admin}"
PASSWORD="${BRIDGELINK_PASSWORD:?Set BRIDGELINK_PASSWORD in .env (see .env.example)}"
ALLOWED="${GATEWAY_ALLOWED_AE_TITLES:-ORTHANC}"
AE_TITLE="${GATEWAY_AE_TITLE:-DMSGATEWAY}"
PORT="${GATEWAY_DICOM_PORT:-11112}"
INGEST_URL="${GATEWAY_INGEST_URL:-http://host.docker.internal:8080/api/instances}"
CHANNEL_ID=5b8f2c1e-3a4d-4e6f-9b7a-1c2d3e4f5a6b   # fixed ID in the template: a re-import updates the same channel

COOKIES=$(mktemp)
CHANNEL=$(mktemp)
trap 'rm -f "$COOKIES" "$CHANNEL"' EXIT
# -k: BridgeLink's certificate is self-signed. The header is BridgeLink's CSRF protection and required on every call.
bl() { curl -sk -b "$COOKIES" -c "$COOKIES" -H 'X-Requested-With: OpenAPI' "$@"; }
expect() { # expect <wanted http code> <step name> <curl args...>
    local want=$1 step=$2; shift 2
    local got; got=$(bl -o /dev/null -w '%{http_code}' "$@")
    if [ "$got" != "$want" ]; then echo "FAILED: $step (HTTP $got, expected $want)" >&2; exit 1; fi
    echo "ok: $step"
}
login() { bl -X POST "$BL/users/_login" --data-urlencode "username=$1" --data-urlencode "password=$2" \
          | grep -o '<status>[A-Z_]*</status>' | sed -E 's/<\/?status>//g' || true; }

# 1. Log in
status=$(login "$USERNAME" "$PASSWORD")
if [ "$status" != "SUCCESS" ]; then
    # A brand-new BridgeLink only accepts admin/admin, and only to change the password ("grace period").
    if [ "$(login admin admin)" = "SUCCESS_GRACE_PERIOD" ]; then
        # A password that breaks BridgeLink's policy is answered with 200 and the broken rules as a list.
        answer=$(bl -X PUT -H 'Content-Type: text/plain' --data-binary "$PASSWORD" "$BL/users/1/password" -w '\n%{http_code}')
        code=$(printf '%s\n' "$answer" | tail -n 1)
        if [ "$code" != 204 ]; then
            rules=$(printf '%s' "$answer" | grep -o '<string>[^<]*</string>' | sed -E 's/<\/?string>//g' | paste -s -d ';' - | sed 's/;/; /g' || true)
            echo "FAILED: BridgeLink rejected BRIDGELINK_PASSWORD as its new password: ${rules:-HTTP $code}" >&2
            exit 1
        fi
        echo "ok: replace the default password"
        status=$(login "$USERNAME" "$PASSWORD")
    fi
fi
if [ "$status" != "SUCCESS" ]; then
    hint="Is BridgeLink up and healthy (docker compose ps)?"
    [ "$status" = "FAIL" ] && hint="Wrong BRIDGELINK_USERNAME or BRIDGELINK_PASSWORD in .env?"
    echo "FAILED: login to $BL as $USERNAME (status '${status:-no answer}'). $hint" >&2
    exit 1
fi
echo "ok: logged in to $BL"

# 2. Our extension replaces the DICOM listener's association check (stored in BridgeLink's database)
expect 204 "register the calling-AE whitelist extension" -X PUT -H 'Content-Type: application/xml' \
    "$BL/extensions/DICOM/properties" --data-binary \
    '<properties><property name="dicomConfigurationClass">io.github.mesonn.bridgelink.AllowedCallingAeDicomConfiguration</property></properties>'

# 3. Allowed senders. This replaces BridgeLink's whole configuration map, which the gateway owns.
expect 204 "allowed calling AE titles: $ALLOWED" -X PUT -H 'Content-Type: application/xml' \
    "$BL/server/configurationMap" --data-binary \
    "<map><entry><string>gateway.allowedCallingAeTitles</string><com.mirth.connect.util.ConfigurationProperty><value>$ALLOWED</value><comment>set by scripts/setup-bridgelink.sh</comment></com.mirth.connect.util.ConfigurationProperty></entry></map>"

# 4. Channel: fill the placeholders, import (override = replace the existing version), deploy
sed -e "s/{{DICOM_PORT}}/$PORT/" -e "s/{{AE_TITLE}}/$AE_TITLE/" -e "s#{{INGEST_URL}}#$INGEST_URL#" \
    bridgelink/channel/dicom-gateway-listener.xml > "$CHANNEL"
if grep -q '{{' "$CHANNEL"; then echo "FAILED: unfilled placeholder in the channel template" >&2; exit 1; fi
expect 200 "import channel ($AE_TITLE on port $PORT → $INGEST_URL)" -X PUT -H 'Content-Type: application/xml' \
    --data-binary @"$CHANNEL" "$BL/channels/$CHANNEL_ID?override=true"
expect 204 "deploy channel" -X POST "$BL/channels/$CHANNEL_ID/_deploy"

# The first "state" is the channel's (the others are its connectors')
state=$(bl -H 'Accept: application/json' "$BL/channels/$CHANNEL_ID/status" | grep -o '"state":"[A-Z]*"' | head -1 | cut -d'"' -f4 || true)
echo "channel state: ${state:-unknown}"
[ "$state" = "STARTED" ]
