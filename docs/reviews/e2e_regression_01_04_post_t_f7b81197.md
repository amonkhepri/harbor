# System UI blocked Harbor setup on Pixel 7

On 2026-12-21 the gate for `a8b38a6d8` reported four failures in
`e2e-20261221T212338Z` (investigation `t_f66dae4b`). All four failed
on the first “Welcome to Harbor” assertion. None reached contact creation,
messaging or conversation list checks.

The corresponding Maestro run started at 22:26:56 local time. Each
`logs/device-logcat.txt` recorded Android displaying Harbor's
`SetupActivity` before the assertion failed. Each failed hierarchy showed
the Android dialog “System UI isn't responding” with Close app and Wait
buttons. The dialog belonged to System UI. A timeout alone cannot identify
which process stopped responding.

## Check the failure before retrying

Match the JUnit timestamp and flow names to the local Maestro run. Inspect
the alert title in the failed step for each flow, without printing the
rest of the hierarchy.

```sh
run="$HOME/.maestro/tests/2026-12-21_222656"
for file in "$run"/0*/screen-hierarchy/*Welcome_to_Harbor.json; do
  printf '%s\n' "${file#"$run"/}"
  jq -er '.. | objects | .attributes? |
    select(.["resource-id"] == "android:id/alertTitle") | .text' "$file"
done
```

For this System UI alert, retry on a fresh emulator after confirming the
launcher has focus. Preserve the original assertions. If the title names
Harbor or the alert is absent, investigate that failure separately.

## Verification on the pinned commit

Built with `./gradlew :briar-android:assembleOfficialDebug` and cold-booted
a read-only Pixel_7 emulator. The launcher initially had focus. Before
installing the test APK, `adb shell dumpsys window` then showed
`Application Not Responding: com.android.systemui` as the focused window.
Boot completion and an initial launcher check alone were insufficient.

After installation, selected **Wait** once as Maestro started the first
flow (02). The unchanged suite passed all four flows in 6m 45s in run
`2026-12-21_223437`, including setup and unlock (01), adding a contact
(02), messaging (03) and the conversation list (04). This verifies app
behavior after recovery. The unattended gate remains susceptible to a
System UI hang. No Harbor code or gate configuration changed.

## Recurrence after t_be23ef9b on f0920abb8

For card `t_a6bffbd8`, gate `e2e-20261221T220946Z` corresponds to Maestro
run `2026-12-21_231512`. All four device logs recorded Android displaying
`SetupActivity`. Each step 004 hierarchy contained the same “System UI
isn't responding” alert. All four flows stopped at the welcome assertion.

On a fresh read-only Pixel_7 cold boot, the following checks reproduced
the obstruction **before installing the APK**. Use the test emulator's
serial for both commands.

```sh
adb -s "$EMU_SERIAL" shell getprop sys.boot_completed
adb -s "$EMU_SERIAL" shell dumpsys window | grep mCurrentFocus
```

The first command returned `1` while the second identified
`Application Not Responding: com.android.systemui`. A screenshot confirmed
the alert over the launcher. Check focus again after installation and
before starting Maestro. Only select **Wait** after verifying the dialog
belongs to System UI. Preserve any app failure for investigation.

After installation I selected **Wait** once. In run `2026-12-21_232714`,
all flows cleared the welcome check, but flow 01 failed at Contacts.
ActivityManager recorded `installPackageLI` stopping Harbor during setup
at 23:33:50. Discard that run as proof of the pinned build.

I reinstalled the official debug APK built from `f0920abb8` and compared
its SHA-256 with the installed base APK before and after the suite. Both
matched. Run `2026-12-21_233557` passed all four unchanged flows in 4m 22s.
This verifies recovery. The unattended gate remains vulnerable to the
System UI alert and concurrent installs on the same emulator.
