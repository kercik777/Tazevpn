#!/usr/bin/env bash
# Makes the one release key this app is signed with from now on, and prints what to put into the repository
# secrets. Run it once, on your own machine, and keep the keystore and its password safe: an APK can never be
# updated by a build signed with any other key, and a lost key cannot be recovered.
#
#   bash scripts/make_signing_key.sh [alias] [output-name]
#
# Needs `keytool` (any JDK 17+) and `gh` (logged in) for the secret commands it prints at the end.
# The files it leaves behind are covered by .gitignore: never commit them.
set -euo pipefail

ALIAS="${1:-vitamin}"
NAME="${2:-vitamin-release}"

if [ -e "$NAME.keystore" ]; then
  echo "$NAME.keystore already exists; refusing to overwrite the key of the app." >&2
  exit 1
fi

# A long random password: it is typed nowhere, only stored in the secrets and in your password manager.
password="$(head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | cut -c1-32)"

keytool -genkeypair -v \
  -keystore "$NAME.keystore" -storetype PKCS12 \
  -storepass "$password" -keypass "$password" \
  -alias "$ALIAS" -keyalg RSA -keysize 4096 -validity 10000 \
  -dname "CN=Vitamin Vpn, O=Vitamin Vpn, C=DE" > /dev/null

base64 -w0 "$NAME.keystore" > "$NAME.keystore.b64"
printf '%s' "$password" > "$NAME.storepass"
chmod 600 "$NAME.keystore" "$NAME.storepass"

echo
echo "Key made: $NAME.keystore (alias $ALIAS, RSA 4096, valid 10000 days)"
echo "SHA-256 of the certificate (the same fingerprint every APK must show):"
keytool -list -v -keystore "$NAME.keystore" -storepass "$password" -alias "$ALIAS" | grep -i "SHA256:" || true
echo
echo "Put it into the repository secrets (kercik777/Tazevpn -> Settings -> Secrets, or:)"
echo "  gh secret set SIGNING_KEYSTORE_B64  < $NAME.keystore.b64"
echo "  gh secret set SIGNING_STORE_PASSWORD < $NAME.storepass"
echo "  printf '%s' '$ALIAS' | gh secret set SIGNING_KEY_ALIAS"
echo "  gh secret set SIGNING_KEY_PASSWORD < $NAME.storepass"
echo
echo "Then keep $NAME.keystore and its password in two safe places, and delete these files from the working copy:"
echo "  rm $NAME.keystore $NAME.keystore.b64 $NAME.storepass"
echo
echo "Check any built APK with: apksigner verify --print-certs app-release.apk"
