# Matrix sign-in validation on a physical Pixel

Date: 2026-12-24. Card: t_6d4aeea4. Follows the evidence in t_e680e6f1 and the
MX-310 sign-in diagnostic.

## Result

**PASS**. No MX-310 failure category was logged.

| Item | Value |
|---|---|
| Commit tested | `6cdb31d02ed98d9271889a6f0c6a20b886411d27` |
| Build | `:briar-android:assembleOfficialDebug`, `-Pharbor.matrixConnector.enabled=true` |
| Device | Pixel 10 Pro (USB), Android 17 |
| Homeserver | Disposable Synapse, `http://127.0.0.1:8008` through `adb reverse tcp:8008` |
| Account | Disposable test account A, one sign-in attempt |

## Evidence

- The Matrix account screen showed "Your Matrix account is connected."
- The app process logged no "Matrix setup failed" line.
- The Synapse log recorded `POST /_matrix/client/v3/login` with status 200 at
  the time of the attempt.

## Device choice

Two physical Pixels were attached: a Pixel 10 Pro over USB and a Pixel 8 over
wireless ADB. The card names no serial. The Pixel 10 Pro was chosen because
`check-phone-connection.sh` selects it and earlier control notes describe the
Pixel 8 as a personal phone excluded from unattended runs.

The Pixel 10 Pro had no Harbor or Briar package before this run. The card's
"install over the existing debug app" step was therefore a fresh install, and
no existing account or app data was involved.

## State left on the device

- Harbor Debug remains installed, with a throwaway local profile
  (`matrixtest`). Its password is the one in the ignored
  `local_profile.env` of the disposable fixture.
- The disposable Matrix account is still signed in. A later run of this card's
  procedure on this device must account for that.
- Harbor Debug was allowed to run in the background, which profile creation
  required. The notification permission was declined.
- The `adb reverse` was removed and the `device:5A290DLCH001BQ` lease released.

## Limits

- Only sign-in was exercised. Messaging, file transfer, encrypted rooms and
  device verification were not tested.
- This pass does not explain the t_e680e6f1 failure, which was seen on a
  different phone and an older commit.
- The run used cleartext HTTP on loopback. It says nothing about sign-in to an
  HTTPS homeserver.
