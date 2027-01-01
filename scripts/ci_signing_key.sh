#!/usr/bin/env bash
# Chooses the release signing key and exports it to $GITHUB_ENV for the Gradle build that follows.
#
#   ENABLED               "true" to sign; anything else leaves the release APK unsigned
#   SECRET_KEYSTORE       base64 of the repository keystore (SIGNING_KEYSTORE_B64), optional
#   SECRET_STORE_PASSWORD, SECRET_KEY_ALIAS, SECRET_KEY_PASSWORD
#                         its store password, key alias and key password (defaults to the store password)
#
# Without the repository keystore a throwaway key is generated for this run: the APK installs, but it does not
# update an APK signed by another run.
set -euo pipefail

if [ "${ENABLED:-false}" != "true" ]; then
  echo "Signing is off for this build."
  exit 0
fi

if [ -z "${SECRET_KEYSTORE:-}" ] && [ -f signing/signing.properties ]; then
  echo "Signing with the keys kept in signing/ of the repository."
  exit 0
fi

if [ -n "${SECRET_KEYSTORE:-}" ]; then
  test -n "${SECRET_STORE_PASSWORD:-}" || { echo "::error::SIGNING_KEYSTORE_B64 is set but SIGNING_STORE_PASSWORD is missing"; exit 1; }
  test -n "${SECRET_KEY_ALIAS:-}" || { echo "::error::SIGNING_KEYSTORE_B64 is set but SIGNING_KEY_ALIAS is missing"; exit 1; }
  {
    echo "SIGNING_KEYSTORE_B64=$SECRET_KEYSTORE"
    echo "SIGNING_STORE_PASSWORD=$SECRET_STORE_PASSWORD"
    echo "SIGNING_KEY_ALIAS=$SECRET_KEY_ALIAS"
    echo "SIGNING_KEY_PASSWORD=${SECRET_KEY_PASSWORD:-$SECRET_STORE_PASSWORD}"
  } >> "$GITHUB_ENV"
  echo "Signing with the release key from the repository secrets."
  exit 0
fi

# cut reads its whole input, so no process of the pipeline is killed by a closed pipe (pipefail).
password="$(head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | cut -c1-28)"
keystore="$RUNNER_TEMP/ephemeral-release.p12"
keytool -genkeypair -v -keystore "$keystore" -storetype PKCS12 -storepass "$password" -keypass "$password" \
  -alias vitamin -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Vitamin Vpn, O=Vitamin Vpn, C=DE" > /dev/null
{
  echo "SIGNING_KEYSTORE_B64=$(base64 -w0 "$keystore")"
  echo "SIGNING_STORE_PASSWORD=$password"
  echo "SIGNING_KEY_ALIAS=vitamin"
  echo "SIGNING_KEY_PASSWORD=$password"
} >> "$GITHUB_ENV"
rm -f "$keystore"
echo "::warning title=Подпись::Ключа в секретах репозитория нет: APK подписан временным ключом, и сборка с другой подписью сбрасывает код устройства, а значит и активацию. Добавьте секреты SIGNING_KEYSTORE_B64, SIGNING_STORE_PASSWORD, SIGNING_KEY_ALIAS, SIGNING_KEY_PASSWORD."
{
  echo "### Подпись"
  echo "Ключа в секретах репозитория нет, поэтому этот APK подписан временным ключом."
  echo "Его можно установить, но для обновления поверх него нужно сначала удалить приложение."
  echo "Постоянный ключ: добавьте секреты SIGNING_KEYSTORE_B64, SIGNING_STORE_PASSWORD, SIGNING_KEY_ALIAS, SIGNING_KEY_PASSWORD."
} >> "$GITHUB_STEP_SUMMARY"
