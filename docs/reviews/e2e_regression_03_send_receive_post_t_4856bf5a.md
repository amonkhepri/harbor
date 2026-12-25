# 03-send-receive-message drawer tap had no effect after 4c4f0151d

For card `t_1fba0c53`, post-delivery gate `e2e-20261224T063013Z` after
`t_4856bf5a` (`4c4f0151d`, MX-321) failed flow 03 with
`Element not found: Text matching regex: Settings`. The other three flows
passed in the same run.

## Findings

- MX-321 changes only `MatrixActiveNotifications.kt` and its test. It adds a
  notification cancel during the Matrix inbox refresh. Flow 03 sets up no
  Matrix account.
- The failure screenshot shows the empty Contacts screen with the drawer
  closed. Maestro tapped (54, 220), on the navigation button, but the drawer
  did not open.
- Same signature as `e2e_regression_03_send_receive_post_t_077fff34.md`.

Failing run, device log times:

| Time | Event |
| --- | --- |
| 07:42:18.5 | `Recreating NavDrawerActivity after signing in` |
| 07:42:21.4 | Relaunched `NavDrawerActivity` finishes drawing |
| 07:42:22.0 | `StartupActivity` destroyed |
| 07:42:24.6 | Maestro taps the navigation button |

The log does not show why the tap had no effect. The emulator was slow at the
time (frames of about 3 s just before), and the run had closed a System UI ANR
dialog before Maestro started.

## Reproduction

Built `:briar-android:assembleOfficialDebug` at `4c4f0151d` and ran flow 03
three times on a headless `Pixel_7` emulator under the `device:Pixel_7` lease:
3/3 passed. Flow 03 ran alone, not as part of the four-flow suite.

## Outcome

No product code changed. The evidence points to an intermittent lost tap, not
a regression from MX-321.

The follow-up suggested for `t_077fff34` still applies (HarborAgent flows, not
changed by this card): in flows 03 and 04, tap the navigation button once more
if "Settings" is not visible.
