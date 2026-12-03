# Launching MedDocs on Google Play

A checklist from a clean checkout to a production release. Work through it in order. Steps 2 and 3 have to be finished before Google Drive backup works for anyone.

> **Status (December 2026):** steps 1 to 6 are done, but Play rejected the app because medical apps must be published from an **organization** developer account. See `docs/PROJECT_STATUS.md` for the current state and how to unblock it.

| | |
|---|---|
| Application ID | `com.meddocs.app` (debug builds: `com.meddocs.app.debug`) |
| Version | `versionName 1.2.0`, `versionCode 1` in `app/build.gradle.kts` |
| Store assets | `play-store/` (icon, feature graphic, screenshots, listing text, policy answers) |
| Privacy policy | `docs/PRIVACY_POLICY.md` (the in-app copy is `app/src/main/res/raw/privacy_policy.txt`) |

---

## 1. Create the upload key (once)

The upload key signs what you upload; Google re-signs the app for users (Play App Signing). Keep the key and its passwords outside the repository and back them up. If you lose it, Play support can reset it, but that takes days.

```bash
mkdir -p ~/keys
keytool -genkeypair -v \
  -keystore ~/keys/meddocs-upload.jks \
  -alias upload -keyalg RSA -keysize 2048 -validity 10000
```

Create `keystore.properties` in the project root. It is git-ignored; never commit it.

```properties
storeFile=/Users/<you>/keys/meddocs-upload.jks
storePassword=...
keyAlias=upload
keyPassword=...
```

Print the SHA-1 fingerprints you will need in step 2:

```bash
keytool -list -v -keystore ~/keys/meddocs-upload.jks -alias upload | grep SHA1     # upload key
keytool -list -v -keystore ~/.android/debug.keystore -storepass android | grep SHA1 # debug key
```

## 2. Google Cloud project for Drive (once)

Everything here is in the [Google Cloud console](https://console.cloud.google.com/), in a project you own.

1. **Enable the API:** APIs & Services > Library > *Google Drive API* > Enable.
2. **OAuth consent screen** (Google Auth Platform > Branding / Audience / Data access):
   - User type **External**; app name **MedDocs**; your support email; developer contact email.
   - App domain: home page and privacy policy URL (the hosted policy from step 5).
   - Data access > Add scope: `.../auth/drive.file` only. It is non-sensitive, so no security assessment is needed.
   - Audience: while in **Testing**, add your own Google accounts as test users. Publish to **In production** before the public release (see `play-store/policy-forms.md`).
3. **Android OAuth clients** (Clients > Create client > Android). Create one per signing certificate; no client ID goes into the code.

   | Client name | Package | SHA-1 from |
   |---|---|---|
   | MedDocs debug | `com.meddocs.app.debug` | debug keystore (step 1) |
   | MedDocs upload | `com.meddocs.app` | upload key (step 1) |
   | MedDocs Play | `com.meddocs.app` | **App signing key** in Play Console > Test and release > App integrity (after step 4) |

   Without the Play client, Drive sign-in fails for everyone who installs from Play. The app then shows: *"Google sign-in isn't set up for this build of MedDocs (OAuth client / SHA-1 mismatch)."*

**Check:** install a debug build, open Storage & backup, tap Connect Google Drive and approve. A `MedDocs` folder with `meddocs-data.json` and a `Documents` subfolder should appear in that account's Drive within about 15 seconds.

## 3. Build the release bundle

```bash
./gradlew clean testDebugUnitTest bundleRelease
# -> app/build/outputs/bundle/release/app-release.aab (signed with the upload key)
```

Before every upload:
- Bump `versionCode` (and `versionName` if needed) in `app/build.gradle.kts`.
- Run the device tests on an emulator or phone: `./gradlew connectedDebugAndroidTest`.
- Keep `app/build/outputs/mapping/release/mapping.txt` for each version. Play uses it to de-obfuscate crash reports; upload it with the bundle if Play asks.

## 4. Create the app in Play Console

1. Create app: name *MedDocs – Patient Records*, default language, **App**, **Free**, accept the declarations. The developer account must be of type **Organization** (with a D-U-N-S number): Play only accepts medical apps from organization accounts.
2. **Test and release > Internal testing > Create release:** upload `app-release.aab` and accept Play App Signing.
3. Copy the **App signing key SHA-1** (App integrity page) into the third OAuth client (step 2.3).
4. Add yourself as an internal tester, install from the Play link, and test Drive connect, sync, restore and backup-file export/import on a real phone.

## 5. Host the privacy policy

Play and Google OAuth both need a public URL. The policy is served by the Cloudflare Worker `meddocs-privacy` at https://meddocs-privacy.hemu161095.workers.dev/.

After editing `docs/PRIVACY_POLICY.md`:
1. Regenerate the in-app copy: `python3 play-store/tools/policy_to_text.py`
2. Regenerate the Worker: `python3 play-store/tools/policy_to_worker.py`, then paste `play-store/privacy-site/worker.js` into the Worker's code editor in the Cloudflare dashboard and deploy (or `npx wrangler deploy`).

## 6. Store listing and policy forms

- Store listing: copy from `play-store/listing.md`, and upload `play-store/icon-512.png`, `play-store/feature-graphic.png` and `play-store/screenshots/*.png`.
- App content: answer using `play-store/policy-forms.md` (privacy policy, ads, app access, content rating, target audience, data safety, health apps).
- New personal developer accounts must run a **closed test with at least 12 testers for 14 days** before production access is granted. Plan for this.

## 7. Release

Promote the tested release from internal to closed testing, then to production (start with a staged rollout, e.g. 20%). Watch Play Console > Quality > Android vitals for crashes in the first days.

---

## Reference

**Running the tests**

```bash
./gradlew testDebugUnitTest            # 205 JVM tests (sync engine, Drive client against a fake server, repository, backup, formatting)
./gradlew connectedDebugAndroidTest    # 26 device tests (Room migration 8→9, DAO queries)
```

**Demo data for screenshots** (debug builds only):

```bash
adb shell am broadcast -n com.meddocs.app.debug/com.example.meddocsapp.DemoDataReceiver
```

**Regenerating store graphics:** `python3 play-store/tools/make_store_assets.py <dir with raw_*.png> <Roboto-Regular.ttf>` (Roboto: `adb pull /system/fonts/Roboto-Regular.ttf`).
