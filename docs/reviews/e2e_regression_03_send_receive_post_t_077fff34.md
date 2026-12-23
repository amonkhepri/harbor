# 03-send-receive-message drawer tap had no effect after 3e5ebbc7c

For card `t_1ce63ef7`, post-delivery gate `e2e-20261223T181419Z` after
`t_077fff34` (`3e5ebbc7c`, MX-281) failed flow 03 with
`Element not found: Text matching regex: Settings`. The other three flows
passed in the same run.

## Findings

- `3e5ebbc7c` changes only `ConnectorConversationActivity.kt` and
  `ConnectorReactionTest.kt`. Flow 03 does not open the connector screen.
- The failure screenshot shows the empty Contacts screen with the drawer
  closed. Maestro tapped (54, 220), on the navigation button, but the drawer
  did not open, so "Settings" never appeared.
- Flow 03 already waits for the empty contact list before that tap.

Failing run, device log times:

| Time | Event |
| --- | --- |
| 19:26:43.8 | `NavDrawerActivity`: `Not signed in, launching StartupActivity` |
| 19:26:53.7 | `Recreating NavDrawerActivity after signing in` |
| 19:26:54.8 | Recreated `NavDrawerActivity` resumes |
| 19:26:55.3 | `StartupActivity` stops |
| 19:26:56.1 | Maestro taps the navigation button |

So the first launch after account creation does pass through
`StartupActivity` and `recreate()`. This contradicts section 2.2 of
`e2e_regression_03_send_receive_message.md`, which concluded that it does not.
The recreation finished before the tap, so the log does not show why the tap
had no effect.

## Reproduction

Built `:briar-android:assembleOfficialDebug` at `3e5ebbc7c` and ran flow 03
five times on a `Pixel_7` emulator under the `device:Pixel_7` lease: 5/5
passed. The failure was not reproduced. Flow 03 ran alone, not as part of the
four-flow suite.

## Outcome

No product code changed. The evidence points to an intermittent lost tap
rather than a regression from MX-281.

Suggested follow-up in the HarborAgent flows (not changed by this card): after
the toolbar tap in flows 03 and 04, tap once more if "Settings" is not visible.
