# MedDocs project status

**Status: parked (3 December 2026).** Version 1.2.0 is finished and tested, but Google Play rejected it because medical apps must be published from an organization developer account. Read this page before picking the project up again.

## Where things stand

| Area | State |
|---|---|
| App | Version 1.2.0 (`versionCode 1`): redesigned UI, Google Drive backup and sync (`drive.file` only), backup-file export/import, onboarding, dark theme |
| Tests | 205 JVM tests (`./gradlew testDebugUnitTest`) and 26 device tests (`./gradlew connectedDebugAndroidTest`) |
| Release bundle | Built and signed with the upload key; uploaded to Play internal testing |
| Privacy policy | Live at https://meddocs-privacy.hemu161095.workers.dev/ (Cloudflare Worker `meddocs-privacy`) |
| Google Cloud | Project "MedDocs" (`meddocs-516605`): Drive API on, OAuth consent screen **In production**, three Android OAuth clients (debug, upload, Play app signing) |
| Play Console | App created, store listing and all App content declarations saved, internal-testing release rolled out, then **rejected** |

## The blocker: Play requires an organization account

On 3 December 2026 Play rejected the app with *"Play Console Requirements: Violation of Play Console Requirements"*. Under that policy, health apps such as medical apps may only be published from an **Organization** developer account. MedDocs is in the Medical category and declares "Healthcare services and management", which is an accurate description of the app. The current account is a personal account, so the app is not available on Google Play, including to internal testers.

Do **not** change the category or the health declarations to get past this. That would misrepresent the app and put strikes on the whole developer account, which also publishes other apps.

### How to unblock it

1. Have a registered legal entity, then request a free D-U-N-S number from Dun & Bradstreet (allow up to a couple of weeks).
2. Create a Play developer account of type **Organization** using that D-U-N-S number (one-time $25 fee), and complete its verification.
3. Transfer the MedDocs app (`com.meddocs.app`) to the new account with Play's app transfer process. The package name, listing and declarations move with it.
4. After the transfer, check Play Console > Test and release > App integrity. If the **app signing key SHA-1** differs from the one registered in Google Cloud, create a new Android OAuth client for `com.meddocs.app` with it (see `docs/PLAY_STORE_LAUNCH.md`, step 2.3).
5. Send the app for review again. Organization accounts do not need the "12 testers for 14 days" closed test.

Until then, testers can get builds outside Play (Firebase App Distribution, or sharing a signed APK). Drive sign-in works for builds signed with the upload key or the debug key.

## Keys and secrets (not in this repository)

| Item | Location |
|---|---|
| Upload key | `~/keys/meddocs-upload.jks` (alias `upload`) on the development Mac |
| Key passwords | `keystore.properties` in the project root (git-ignored) and `~/keys/meddocs-upload.properties.backup` |

Back the key and its passwords up somewhere other than the development Mac (for example a password manager). If they are lost, Play support can reset the upload key, which takes a few days.

## Updating the privacy policy

Edit `docs/PRIVACY_POLICY.md`, then:

```bash
python3 play-store/tools/policy_to_text.py     # in-app copy (res/raw/privacy_policy.txt)
python3 play-store/tools/policy_to_worker.py   # play-store/privacy-site/worker.js
```

Paste `play-store/privacy-site/worker.js` into the `meddocs-privacy` Worker in the Cloudflare dashboard and deploy.

## Related documents

- `docs/PLAY_STORE_LAUNCH.md`: the full launch checklist
- `play-store/listing.md`: store listing text
- `play-store/policy-forms.md`: the App content answers that were submitted
