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
