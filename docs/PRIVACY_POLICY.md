# MedDocs Privacy Policy

**Last updated: 3 December 2026**

MedDocs ("the app") is a patient-record app for healthcare professionals. This policy explains what happens to the information you put into it.

**The short version:** your records live on your phone. If you choose, the app keeps a copy in cloud storage that *you* own (currently Google Drive). The developer of MedDocs runs no servers and never receives, sees or stores your data.

---

## 1. Who controls the data

You do. MedDocs is a tool that runs on your device. The developer does not operate any backend service, does not have an account system, and has no technical way to access the records you create. For patient information you enter, you (or your organisation) are the data controller and are responsible for using the app in line with the rules that apply to you.

## 2. What the app stores on your phone

| Data | Examples | Why |
|---|---|---|
| Patient details | Name, bed number, hospital ID, age, sex, diagnosis, admission and discharge dates, tags | Keeping patient records |
| Documents | Photos, scans, PDFs, videos, voice notes and text notes you attach | Supporting the record |
| Recycle bin | Patients and documents you deleted, for a period you choose (7 days by default) | Undoing mistakes |
| Settings | Your storage choice, Wi-Fi-only preference, the email address of the connected Google account, a random install ID | Making the app work |
| Diagnostic logs | App events and errors, only if you turn on developer mode; deleted after 2 days | Troubleshooting |

Everything is kept in the app's private storage, protected by Android's app sandbox and your device's encryption. Android's automatic cloud backup is turned off for MedDocs, so nothing is copied off the phone without your choice.

## 3. Optional: your own cloud storage (Google Drive)

You can connect your own Google Drive so your records survive a lost or replaced phone. This is optional; the app works fully without it.

When you connect Google Drive:

- **What is uploaded:** your patient details (as one data file, `meddocs-data.json`) and every attached document, into a folder called **MedDocs** in *your* Drive.
- **Where it goes:** directly from your phone to Google over an encrypted (HTTPS) connection. It never passes through any server run by the developer.
- **What access the app gets:** only the `drive.file` permission. MedDocs can see and change only the files it created itself. It cannot see anything else in your Drive.
- **Your Google account:** the app stores the email address of the connected account on your phone, to show you which account is in use. It is not sent anywhere else.
- **Who else can see it:** your Drive is governed by your Google account and [Google's Privacy Policy](https://policies.google.com/privacy). Files in the MedDocs folder are private to you unless you share them yourself.
- **Disconnecting:** "Disconnect" in *Storage & backup* revokes the app's access. The copy in your Drive stays there, because it is yours. Delete the MedDocs folder in Drive if you no longer want it.
- **Restoring:** on a new phone, connecting the same Google account lets you restore your records from that folder.

**Google API Services:** MedDocs' use and transfer of information received from Google APIs adheres to the [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy), including the Limited Use requirements. Data obtained through Google APIs is used only to store and restore your own records in your own Drive. It is not used for advertising, not sold, not transferred to anyone else, and not read by humans.

## 4. Backup files

From *Storage & backup* you can export all records to a `.zip` file at a location you pick (for example your phone's storage, a USB drive or another cloud app), and restore from such a file. Backup files are **not encrypted**. Store them somewhere safe, and treat them like the patient records they contain.

## 5. Sharing

When you use "Share" on a document, Android sends it to the app you choose (email, messaging and so on). After that, the receiving app's terms apply. MedDocs never shares anything without you starting it.

## 6. What MedDocs does not do

- No analytics, tracking or usage statistics
- No advertising and no advertising identifiers
- No crash-reporting services
- No location, contacts or other-app data
- No selling or transferring of data to anyone

## 7. Permissions

| Permission | Used for | Required? |
|---|---|---|
| Camera | Taking photos of documents and wounds inside the app | Optional |
| Microphone | Recording voice notes | Optional |
| Internet and network state | Talking to your own cloud storage, only if you connect it | Only for cloud storage |

You can refuse any optional permission and keep using the rest of the app.

## 8. Keeping and deleting data

- Records stay until you delete them. Deleted items wait in the recycle bin for the period you choose, then are permanently removed (from the phone, and moved to Drive's trash at the next sync).
- To remove everything from the phone: uninstall the app, or use Android Settings > Apps > MedDocs > Storage > Clear storage.
- To remove everything from your cloud storage: delete the **MedDocs** folder in your Google Drive and empty Drive's trash.
- You can revoke MedDocs' Drive access at any time from the app, or from your Google Account at [myaccount.google.com/permissions](https://myaccount.google.com/permissions).

## 9. Security

On the phone, data is protected by Android's app sandbox and device encryption; use a screen lock. Data in transit to Google Drive uses TLS, and Google encrypts data at rest. Backup files you export are not encrypted (see section 4).

## 10. Children

MedDocs is for healthcare professionals. It is not directed to children and is not intended for anyone under 18.

## 11. Medical disclaimer

MedDocs is a record-keeping tool. It does not provide medical advice, diagnosis or treatment, and it does not check the information you enter.

## 12. Changes

If this policy changes, the new version will be published at the same address with a new date, and significant changes will be mentioned in the app's release notes.

## 13. Contact

Questions about this policy: hemu161095@gmail.com
