#!/bin/bash
# Start the backend. On the corporate network outbound HTTPS goes through a TLS proxy, so calls
# to Google APIs, AMFI India, etc. fail PKIX validation unless the project-local truststore
# (JDK cacerts + corporate root CA, see tools/regen-truststore.sh) is used. Off that network
# the JDK's own trust store is right, so a missing truststore.p12 is skipped.
DIR="$(cd "$(dirname "$0")" && pwd)"
# Database. When backend/local.env exists (written by tools/neon-to-local.sh) the backend uses that
# local Postgres, starting it if needed, whatever DB_* the shell already holds. DB_TARGET=neon keeps
# the shell's DB_* instead (e.g. after `source neon.env`).
if [ -f "$DIR/local.env" ] && [ "${DB_TARGET:-local}" != neon ]; then
  set -a; source "$DIR/local.env"; set +a
  "$DIR/tools/neon-to-local.sh" start >/dev/null \
    || { echo "Could not start the local Postgres: see server.log in ${PGDATA_LOCAL:-~/marketai-pgdata}" >&2; exit 1; }
  echo "Database: local Postgres on localhost:$DB_PORT/$DB_NAME" >&2
elif [ -n "${DB_HOST:-}" ]; then
  echo "Database: remote, from the DB_* settings in this shell" >&2
else
  echo "Database: none set, so the localhost default from application.yml" >&2
fi
# Ports and public (ngrok) address: config/app-urls.env, shared with the Vite dev server. A value in
# that file wins over whatever the shell holds, so an old exported ngrok URL can't linger.
URLS="$DIR/../config/app-urls.env"
unset BACKEND_PORT FRONTEND_PORT PUBLIC_URL EXTRA_ALLOWED_ORIGINS
if [ -f "$URLS" ]; then
  unset GMAIL_REDIRECT_URI FRONTEND_URL
  source "$URLS"
fi
PUBLIC_URL="${PUBLIC_URL%/}"
LOCAL_UI="http://localhost:${FRONTEND_PORT:-5173}"
export SERVER_PORT="${BACKEND_PORT:-8089}"
export FRONTEND_URL="${FRONTEND_URL:-${PUBLIC_URL:-$LOCAL_UI}}"
export GMAIL_REDIRECT_URI="${GMAIL_REDIRECT_URI:-${PUBLIC_URL:-http://localhost:$SERVER_PORT}/api/gmail/callback}"
if [ -f "$URLS" ] || [ -z "${CORS_ALLOWED_ORIGINS:-}" ]; then
  CORS_ALLOWED_ORIGINS="$LOCAL_UI,http://localhost:3000,http://localhost:5173,http://localhost:5174"
  CORS_ALLOWED_ORIGINS="$CORS_ALLOWED_ORIGINS${PUBLIC_URL:+,$PUBLIC_URL}${EXTRA_ALLOWED_ORIGINS:+,$EXTRA_ALLOWED_ORIGINS}"
fi
export CORS_ALLOWED_ORIGINS
echo "Backend: http://localhost:$SERVER_PORT   UI: $FRONTEND_URL" >&2
echo "Gmail callback (must be registered in Google Cloud Console): $GMAIL_REDIRECT_URI" >&2
JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@25/libexec/openjdk.jdk/Contents/Home}"
if [ ! -x "$JAVA_HOME/bin/java" ]; then
  JAVA_HOME="$(/usr/libexec/java_home -v 25 2>/dev/null)" || { echo "Java 25 not found (brew install openjdk@25)" >&2; exit 1; }
fi
TRUST=()
if [ -f "$DIR/truststore.p12" ]; then
  TRUST=(-Djavax.net.ssl.trustStore="$DIR/truststore.p12" -Djavax.net.ssl.trustStoreType=PKCS12
         -Djavax.net.ssl.trustStorePassword=changeit)
else
  echo "truststore.p12 not found: using the JDK's trust store (on the corporate network, run tools/regen-truststore.sh)" >&2
fi
# Run from a copy so a `mvn package` during development can't swap classes out from under the
# running process (that shows up as NoClassDefFoundError mid-sync). The copy lives outside
# target/ so `mvn clean` can't delete it either. Restart to pick up a build.
JAR="$(ls "$DIR/target/"*.jar 2>/dev/null | head -1)"
[ -n "$JAR" ] || { echo "No jar in target/: build first with  mvn -q package -DskipTests" >&2; exit 1; }
RUN_JAR="$DIR/.run/app.jar"
mkdir -p "$DIR/.run" && cp "$JAR" "$RUN_JAR"
exec "$JAVA_HOME/bin/java" "${TRUST[@]}" -jar "$RUN_JAR" "$@"
