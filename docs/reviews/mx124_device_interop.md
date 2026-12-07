# MX-124 Matrix Notification Mute And Tap Routing: Device Evidence

- Task: `t_baff6d5c`
- Workspace HEAD / review base: `91f54bab23043b88ad4353443a47cd224b0bcaa8`
- Overall result: **BLOCKED at phase 0 (environment). This is not a pass.**
- Scope: evidence report only. No product code, tests or Java were changed.

## Environment audit

| Item | Observation |
| --- | --- |
| Physical device | 1 authorized device attached over adb (wireless); check-phone-connection reported `phone_connected: true` |
| Installed build | `org.briarproject.briar.android.debug`, versionName `1.5.17`, last updated 2026-12-06 13:09 |
| SDK pin | `org.matrix.rustcomponents:sdk-android:26.08.05` (as recorded for MX-120/MX-122; not re-derived) |
| Disposable homeserver | **Not reachable.** `GET http://127.0.0.1:8008/_matrix/client/versions` returned no response (curl code 000). No `synapse_homeserver` or `docker` on the host. |
| Independent Matrix client | **Not available.** No peer client or provisioned peer account on this host. |
| Disposable accounts | Not verified. Credentials and secrets were deliberately not read. |

## Per-step result

| Phase | Result | Note |
| --- | --- | --- |
| 0. Disposable homeserver, accounts, independent client and logged-in Harbor available | **BLOCKED** | Failed phase. See the audit above. |
| 1. Remote send with Harbor active produces exactly one generic notification | NOT RUN | Depends on phase 0 |
| 2. Repeated sync callbacks for the same event do not duplicate the notification | NOT RUN | Depends on phase 0 |
| 3. Muted room stays silent on remote send | NOT RUN | Depends on phase 0 |
| 4. Tapping the notification opens the exact room | NOT RUN | Depends on phase 0 |
| 5. Logout fences stale callbacks (no notification after logout) | NOT RUN | Depends on phase 0 |

Sanitized counts: 0 of 5 live steps executed, 0 passed, 0 failed, 1 blocked prerequisite phase. No ignored artifacts were produced. No notification content was captured. No retries were made.

## Non-claims

No claim is made about notification generation, de-duplication, mute behavior, tap routing or logout fencing on the device. Existing host/fake-SDK proofs are unchanged and do not substitute for this result.

## To unblock

Dan provisions a disposable homeserver reachable from the Pixel (for example via `adb reverse`), two disposable accounts, an independent client, and Harbor logged in. Then re-queue MX-124 so the steps run serially on the exclusive device. Any defect found needs its own card.
