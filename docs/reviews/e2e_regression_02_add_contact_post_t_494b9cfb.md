# Gboard auto-update closed SetupActivity during 02-add-contact on c233bdcd1

For card `t_876f9dbe`, post-delivery gate `e2e-20261222T103825Z` after
`t_494b9cfb` (`c233bdcd1`, MX-211) failed `02-add-contact` with
`Element not found: Id matching regex: org.briarproject.briar.android.debug:id/next`
while `04-conversation-list`, `01-setup-login`, and `03-send-receive-message`
passed immediately afterward on the same APK and emulator.

## Root cause from gate artifacts

Commit `c233bdcd1` only modified four Matrix credential-entry files
(`MatrixSetupActivity.kt`, `activity_matrix_setup.xml`,
`strings_matrix_account_actions.xml`, and `MatrixSetupActivityTest.kt`), none
of which run during Harbor account onboarding or the four Maestro flows.

Matching `maestro-debug/.maestro/tests/2026-12-22_113957/02-add-contact/`
against its `logs/device-logcat.txt` (device clock 30 seconds behind host
clock) shows the failure sequence:

1. Flow `02-add-contact` launched Harbor, tapped `nickname_entry` (opening
   Gboard pid `1510`), and typed `MaestroQA` (`11:39:44`–`11:39:45` device
   time; `11:40:14`–`11:40:16` host time).
2. Mid-typing, Google Play Store (`Finsky:background`, `reason=auto_update`)
   completed an auto-update of Gboard (`com.google.android.inputmethod.latin`,
   versionCode `176125094`):
   - `11:39:44.963`: `WindowOnBackDispatcher` detached
     `ImeBackAnimationController`, restoring `SetupActivity`'s back callback.
   - `11:39:44.991`: `InputDispatcher` disposed the broken `InputMethod`
     channel.
   - `11:39:45.154` / `11:39:45.231`: `ActivityManager` force-stopped Gboard
     (`pkg removed`) and `InputMethodManagerService` reinstalled it
     (`state:INSTALLED` at `11:39:46.470`).
3. Maestro then ran `hideKeyboard` (`11:40:16.618` host time), which dismisses
   the IME via the Back key (`HIDE_SOFT_INPUT_BY_BACK_KEY`, confirmed in
   passing flow `04-conversation-list` at `11:40:17.924`). Because Gboard had
   just been torn down by the package update, no soft keyboard consumed the
   Back event.
4. `SetupActivity` received Back and closed cleanly (`Transition #9`,
   `type = CLOSE` at `11:39:46.946`; `Pausing`/`Stopping`/`Destroying
   SetupActivity` at `11:39:46.974`–`11:39:47.673`), returning to
   `NexusLauncherActivity`.
5. Step 8 (`tapOn: org.briarproject.briar.android.debug:id/next`) timed out
   after 17.134 seconds against the Pixel home screen, captured in
   `screenshots/step-008-tapOnElement-org.briarproject.briar.andr.png`.

Once Gboard's update settled, the remaining three flows ran and passed on the
same install.

## Verification on c233bdcd1

- Built `:briar-android:assembleOfficialDebug` and ran
  `:briar-android:testOfficialDebugUnitTest --tests org.briarproject.briar.android.matrix.MatrixSetupActivityTest`
  on `c233bdcd1` (`BUILD SUCCESSFUL`).
- Cold-booted a fresh read-only `Pixel_7` emulator (`emulator-5682`,
  `-no-snapshot`) with `NexusLauncherActivity` focused and installed
  `briar-android-official-debug.apk`.
- Verified the installed base APK SHA-256 matched the build output
  (`ef346254bb68eff191ecfa9e0326ea4de836d0d90a01cd8feb2d858ec27af3f8`) both
  before and after the run.
- Ran the unchanged four-flow Maestro suite against `emulator-5682`:
  `02-add-contact` (68.69s), `04-conversation-list` (76.311s),
  `01-setup-login` (54.44s), and `03-send-receive-message` (74.114s) all
  passed (`4/4` flows, `0` failures, `273.58s` total).

No Harbor product code regressed or changed. Note that the unattended gate's
`-no-snapshot` Play-Store emulator remains exposed to background Play Store
Gboard updates coinciding with Maestro's `hideKeyboard` step unless handled in
control-plane gate/flow tooling.
