# 01 and 03 timed out on the first screen after e139b1890

For card `t_3aa38a29`, post-delivery gate `e2e-20261223T200853Z` after
`t_793628e1` (`e139b1890`, MX-283) failed flows 01 and 03 with
`Assertion is false: "Welcome to Harbor" is visible`. Flows 02 and 04 passed in
the same run.

## Findings

- `e139b1890` changes only `MatrixSetupActivity.kt`,
  `activity_matrix_setup.xml` and `MatrixRecoveryUnavailableTest.kt`. Neither
  flow opens Matrix setup.
- The failure screenshot of flow 01 shows "Welcome to Harbor".
- Both failures are the first assertion after a clean-state launch. It ran for
  23 s (flow 01) and 25 s (flow 03) before failing.
- The app was still starting. No Harbor crash or ANR was looked for beyond the
  launch lines below.

Time from app process start to `SetupActivity` displayed (device log):

| Flow | Failing gate run | Rerun on the same commit |
| --- | --- | --- |
| 01 | 19.5 s (failed) | 5.3 s |
| 02 | 11.6 s | 7.0 s |
| 03 | 24.3 s (failed) | 5.7 s |
| 04 | 7.2 s | 5.7 s |

## Reproduction

Built `:briar-android:assembleOfficialDebug` at `e139b1890` and ran the full
four-flow suite on a `Pixel_7` emulator under the `device:Pixel_7` lease: 4/4
passed. The failure was not reproduced. The host was not idle: the one-minute
load average was 26 when the suite started and 21 when it ended, on 10 cores.
System UI showed an "isn't responding" dialog after boot, closed before the
flows ran as the gate does.

## Outcome

No product code changed. The evidence points to slow app startup on a loaded
host, not a regression from MX-283. Host load during the failing run was not
measured.

Suggested follow-up in the HarborAgent flows (not changed by this card): use a
bounded `extendedWaitUntil` (for example 60 s) for the first "Welcome to Harbor"
check in all four flows.
