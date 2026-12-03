# Play Console policy forms: suggested answers

These are found under Play Console > Policy and programs > App content. The answers follow from how the app works (see `docs/PRIVACY_POLICY.md`). You submit them and are responsible for them, so read each one before you do.

## Privacy policy

https://meddocs-privacy.hemu161095.workers.dev/ (Cloudflare Worker built from `docs/PRIVACY_POLICY.md`, see `docs/PLAY_STORE_LAUNCH.md` step 5).

## Ads

No, the app does not contain ads.

## App access

"All or some functionality is restricted": **No**. Everything works without an account. Google Drive backup is optional and uses the reviewer's own Google account. Add a note:

> No login is needed. To try cloud backup, open Storage & backup and tap Connect Google Drive with any Google account. MedDocs only creates and reads files in a "MedDocs" folder in that Drive.

## Content rating (IARC questionnaire)

- Category: **Reference, News, or Educational** (or "All other app types")
- Violence, sexuality, language, controlled substances, gambling: **No**
- Users can interact or exchange content: **No** (sharing goes through other apps the user picks)
- Shares the user's location: **No**
- Allows purchases: **No**

The expected rating is "Everyone" / PEGI 3.

## Target audience and content

- Target age: **18 and over** only
- The app is not designed to appeal to children

## Data safety

Google counts data as "collected" when the app sends it off the device, even if it goes to the user's own Google account. The cautious, accurate answer for the optional Drive backup is below.

**Does your app collect or share any of the required user data types?** Yes

**Is all of the user data collected by your app encrypted in transit?** Yes (HTTPS to Google Drive)

**Do you provide a way for users to request that their data is deleted?** Yes. Users delete records in the app, and delete the MedDocs folder in their Drive.

Data types, all marked **Collected: yes · Shared: no · Processed ephemerally: no · Optional (users can choose)**, purpose **App functionality**:

| Category | Data type | Why |
|---|---|---|
| Health and fitness | Health info | Diagnoses and notes in patient records, backed up to the user's Drive |
| Personal info | Name; Other info (bed, hospital ID, age, sex) | Patient details in the backup |
| Photos and videos | Photos; Videos | Attached documents |
| Audio | Voice or sound recordings | Voice notes |
| Files and docs | Files and docs | Attached PDFs and documents |

Not collected: location, contacts, app activity, web browsing, device IDs, financial info, messages, calendar. The Google account email is stored only on the phone, never sent anywhere else, so it is not collected.

**Data shared with third parties:** none. Uploads go to the user's own Google Drive, which the user chooses and controls; MedDocs has no server and no other recipient.

## Health apps declaration

Play requires this for health and medical apps.

- Feature: **Medical records / health record management** (for healthcare professionals)
- The app is **not** a regulated medical device and makes no diagnostic or treatment claims. The disclaimer is in the description and in the privacy policy.
- It does not use Health Connect, sensors or wearables.

## Government apps, financial features, news

No.

## Google Drive (OAuth) verification

MedDocs only requests `https://www.googleapis.com/auth/drive.file`, which Google classes as **non-sensitive**, so no security assessment is needed. The OAuth consent screen still has to be published "In production"; while it is in "Testing", only listed test users can connect and their access expires after 7 days. If you show a logo on the consent screen, Google verifies the brand (usually a few days) and wants:

- the hosted privacy policy URL, which includes the Limited Use statement (section 3 already does)
- a home page URL and an authorised domain you own
- the support email
