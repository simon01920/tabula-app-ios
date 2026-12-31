# Switching on Google Drive sync

The code is finished but off: `GOOGLE_DRIVE_SYNC` in `android/app/build.gradle.kts` is `false`, and Settings says "Not Available".
Google only gives access to an app it knows, so you have to register it once. This is free. Nothing here is secret: an Android client has
no password, and no ID goes into the code. Google recognises the app by its name and signing key.

Menu names in the Google console change now and then; I could not click through them.

## 1. Register the app
1. Open <https://console.cloud.google.com>, sign in with the account that should own Tabula, create a project named `Tabula`.
2. **APIs & Services › Library**: search "Google Drive API", press **Enable**.
3. **Google Auth Platform** (or "OAuth consent screen") **› Branding**: app name `Tabula`, your support e-mail, the home page and privacy
   policy addresses.
4. **Audience**: `External`. Leave it in testing and add your own Google account as a test user.
5. **Data access › Add scopes**: only `https://www.googleapis.com/auth/drive.appdata`. Google lists it as non-sensitive: Tabula sees its
   own hidden folder, never the user's files.

## 2. One client per signing key
The app is signed with a different key on this PC, in your release build and by Google Play. Each needs its own client:
**Clients › Create client › Android**, package name `sk.simondev.tabula`, and the SHA-1 of the key.

| Key | Where to find the SHA-1 |
|---|---|
| Debug (this PC) | `keytool -list -v -keystore "%USERPROFILE%\.android\debug.keystore" -alias androiddebugkey -storepass android` |
| Your upload key | the same command with your keystore; it asks for the password (never put it in the repository) |
| Google Play | Play Console › Tabula › App integrity › App signing key certificate |

## 3. Switch it on
1. Set `buildConfigField("boolean", "GOOGLE_DRIVE_SYNC", "true")` in `android/app/build.gradle.kts`.
2. The settings section must show the switch when `CloudSyncController.isAvailable` is true (iOS: `CloudSyncSettingsSection`).
3. Say so in the app: `settings.about.privacy.body` in `android/l10n/overrides/platform/` (all 13 languages) does not mention Google Drive while it is off.
4. Build and install.

## 4. Check on two phones (or a phone and an emulator with Google Play)
1. Phone A with data: turn sync on, choose the account, allow. The line under the switch says "Last synced …".
2. Phone B, fresh install, same account: the data appears after onboarding is skipped or finished. With data on both, the question
   "Data on This Device and in Google Drive" must come first.
3. Change the same lesson on both while offline, then go online and open both apps twice: both show the same result.
4. drive.google.com › Settings › Manage apps › Tabula › Delete hidden app data: sync switches itself off, the data on the phone stays.
5. Remove Tabula under myaccount.google.com › Third-party apps: the line asks to sign in again.

A sign-in that closes at once almost always means a wrong SHA-1 or package name (step 2).

## 5. Before releasing
- **Audience › Publish app**, otherwise only test users can sign in.
- Mention Google Drive in the privacy policy and in Play's Data safety form (data is stored in the user's own account).
- Google asks for a way to disconnect the account inside the app: `AuthorizationClient.revokeAccess`. Not built yet.
- In the background a job syncs once after the app was left and then every hour (`CloudSyncWorker`).

## Trying it without Google

`android/tools/fake-drive.sh` runs the fake Drive of the tests on this computer; its head says how to build a debug app that talks to it. Release
builds cannot (`DRIVE_TEST_SERVER` is empty there).
