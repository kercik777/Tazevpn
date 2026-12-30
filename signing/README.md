# Signing credentials

Do not commit signing keystores, passwords, or local signing configuration. The `.gitignore` excludes PKCS12 keystores and `signing.properties`.

For release builds, configure the signing values through the repository's CI secret mechanism. Local development builds can use Android's debug signing; keep any local release credentials outside version control.
