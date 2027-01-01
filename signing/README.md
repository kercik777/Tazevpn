# Signing keys

This folder holds the release keys of the project. They are kept in the repository on purpose: **every build - the CI
workflow and a local one - must be signed with the same key**, because Android derives the phone's `ANDROID_ID` from
the app's signing certificate, and the activation key is issued against that `ANDROID_ID`. A build signed with another
key gives the phone another id, and every key already issued stops matching ("the key was issued for another device").

| File | What it signs | Alias | Password |
|---|---|---|---|
| `vitamin-vpn.p12` | the app, `tkm.vitamin.vpn` | `vitamin` | in `signing.properties` |
| `vitamin-keygen.p12` | KeyGen, `tkm.vitamin.keygen` | `keygen` | in `signing.properties` |

`signing.properties` is read by `buildSrc/src/main/kotlin/Helpers.kt` when the CI secrets are absent, which is how a
build from a downloaded copy of this repository signs exactly like the released APKs. The CI secrets
(`SIGNING_KEYSTORE_B64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS`, `SIGNING_KEY_PASSWORD`) take precedence - if they
are set to another key, the two builds stop matching, so either keep them equal to these files or leave them unset.

**Never replace these files.** Losing or rotating a key invalidates the activation of every user at once.
