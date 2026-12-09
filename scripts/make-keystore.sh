#!/usr/bin/env bash
# Creates the permanent signing key for OpenTV and prints the values to store as GitHub secrets.
# Needs Java's keytool (installed with the JDK / Android Studio). On Windows run it in Git Bash.
#
# KEEP opentv-release.jks SAFE (backup!) and never commit it. If you lose it you can never publish an
# update that installs over existing apps - everybody would have to uninstall and reinstall.
set -euo pipefail

ALIAS="opentv"
OUT="opentv-release.jks"

if [ -e "$OUT" ]; then
  echo "$OUT already exists - refusing to overwrite it." >&2
  exit 1
fi

read -rsp "Choose a password for the key (at least 6 characters): " PASS
echo
keytool -genkeypair -v \
  -keystore "$OUT" -alias "$ALIAS" \
  -keyalg RSA -keysize 2048 -validity 36500 \
  -storepass "$PASS" -keypass "$PASS" \
  -dname "CN=OpenTV, O=OpenTV, C=BD"

if base64 --help 2>&1 | grep -q -- '-w'; then
  B64=$(base64 -w0 "$OUT")
else
  B64=$(base64 < "$OUT" | tr -d '\n')   # macOS
fi

cat <<MSG

Done. Now open your GitHub repository -> Settings -> Secrets and variables -> Actions -> New repository secret
and create these four secrets:

  KEYSTORE_PASSWORD = (the password you just typed)
  KEY_PASSWORD      = (the same password)
  KEY_ALIAS         = $ALIAS
  KEYSTORE_BASE64   = (the long text below)

$B64

Then keep $OUT in a safe place (cloud drive / password manager) - do NOT upload it to the repository.
MSG
