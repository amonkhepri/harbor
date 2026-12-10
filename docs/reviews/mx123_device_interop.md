# MX-123 Matrix Read Receipts And Manual Unread: Device Evidence

- Task: `t_791a11b0`
- Workspace HEAD / review base: `e304d5f04309e59590170d3512d902e77d23a86a`
- Overall result: **BLOCKED at phase 0 (environment). This is not a pass.**
- Scope: evidence report only. No product code, tests or Java were changed.

## Environment audit

| Item | Observation |
| --- | --- |
| Physical device | 1 authorized device attached over adb (wireless); check-phone-connection reported `phone_connected: true` |
| Installed build | `org.briarproject.briar.android.debug`, versionName `1.5.17`, last updated 2026-12-06 13:09 |
| SDK pin | `org.matrix.rustcomponents:sdk-android:26.08.05` (as recorded for MX-120/MX-121/MX-125; not re-derived) |
| Homeserver | A Synapse-compatible server answers on host loopback `127.0.0.1:8008` (`/_matrix/client/versions` returned HTTP 200). Nothing records it as the sanctioned disposable server. |
| Device reachability | `adb reverse --list` is empty: the Pixel has no route to the host loopback homeserver. Not changed. |
| Disposable accounts | **Not verified.** Credentials and secrets were deliberately not read; no account was registered. |
| Independent Matrix client | **Not available.** No peer client or provisioned peer account on this host. |
| Harbor logged in | Not verified. |

## Per-step result

| Phase | Result | Note |
| --- | --- | --- |
| 0. Disposable homeserver, two accounts, independent client and logged-in Harbor available | **BLOCKED** | Failed phase: no independent client or provisioned accounts; device has no homeserver route. |
| 1. Remote send increments Harbor unread state | NOT RUN | Depends on phase 0 |
| 2. Opening the room publishes a read receipt visible at the peer | NOT RUN | Depends on phase 0 |
| 3. Manual unread returns the room to the inbox as unread | NOT RUN | Depends on phase 0 |
| 4. Manual unread produces no false remote read receipt at the peer | NOT RUN | Depends on phase 0 |

Sanitized counts: 0 of 4 live steps executed, 0 passed, 0 failed, 1 blocked prerequisite phase. No ignored artifacts were produced. No retries were made.

## Non-claims

No claim is made about unread counting, receipt publication or manual-unread behaviour on the device. No typing or notification delivery claim. Existing host/fake-SDK proofs are unchanged and do not substitute for this result.

## To unblock

Dan confirms the loopback server is the disposable homeserver, provisions two disposable accounts and an independent client, exposes the server to the Pixel (for example `adb reverse tcp:8008 tcp:8008`), and logs Harbor in. Then re-queue MX-123 so the steps run serially on the exclusive device. Any defect found needs its own card.
