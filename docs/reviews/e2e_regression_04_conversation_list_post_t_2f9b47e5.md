# Flow 04 failure after t_2f9b47e5 (c63652e87): not reproduced

Card `t_50cd4b52`, gate run `e2e-20261222T224400Z`.

## Evidence

- Flows 01-03 passed. Flow 04 failed with `Element not found: Text matching
  regex: Settings`.
- The failure screenshot shows the empty Contacts screen with the navigation
  drawer closed. The preceding step tapped the toolbar at (5%, 50%), which
  Maestro reported as completed.
- c63652e87 changes only the Matrix connector forward picker, its string
  resource and its test. Flow 04 does not open those screens.

## Reproduction

Built `:briar-android:assembleOfficialDebug` at c63652e87 and ran the
unchanged flow 04 three times on a Pixel_7 emulator under the
`device:Pixel_7` lease, with the Play Store disabled as the gate does.
All three runs passed.

## Assessment

Intermittent failure: the drawer did not open after one toolbar tap. Why the
tap had no effect is not established. The device log shows the activity
relaunch after sign-in about four seconds before the tap, so the transition
race fixed in flow 03 (t_47aabd8d) is not shown to apply here.

No product code changed.

## Suggested gate change (HarborAgent, not made here)

In `agent-files/qa-e2e/flows/04-conversation-list.yaml`, repeat the drawer
tap once if `Settings` is not visible after the first tap.
