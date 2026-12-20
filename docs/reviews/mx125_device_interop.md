# MX-125 Matrix Device Verification Cancel And Mismatch: Device Evidence

- Task: `t_82ddffde`
- Workspace HEAD / review base: `ae588f86859c2c5c6f96f7b566138f07d169b5bf`
- Overall result: **BLOCKED at phase 0 (environment). This is not a pass.**
- Scope: evidence report only. No product code, tests or Java were changed.

## Environment audit

| Item | Observation |
| --- | --- |
| Physical device | 1 authorized device attached over adb; check-phone-connection reported `phone_connected: true` |
| Installed build | `org.briarproject.briar.android.debug`, versionName `1.5.17`, last updated 2026-12-06 13:09 |
| SDK pin | `org.matrix.rustcomponents:sdk-android:26.08.05` (as recorded for MX-120/MX-122/MX-124; not re-derived) |
| Disposable homeserver | **Not reachable.** `GET http://127.0.0.1:8008/_matrix/client/versions` returned no response (curl code 000). No `synapse_homeserver` or `docker` on the host. |
| Independent Matrix client | **Not available.** No peer client or provisioned peer account on this host. |
| Disposable accounts | Not verified. Credentials and secrets were deliberately not read. |

## Per-step result

| Phase | Result | Note |
| --- | --- | --- |
| 0. Disposable homeserver, accounts, independent client and logged-in Harbor available | **BLOCKED** | Failed phase. See the audit above. |
| 1. Cancel a verification request from each side | NOT RUN | Depends on phase 0 |
| 2. Emoji mismatch leaves the peer device untrusted | NOT RUN | Depends on phase 0 |
| 3. One matching confirmation marks the peer device verified | NOT RUN | Depends on phase 0 |
| 4. Trust state after app restart matches the pre-restart state | NOT RUN | Depends on phase 0 |
| 5. Actual SDK unsupported outcome, if any | NOT RUN | Depends on phase 0 |

Sanitized counts: 0 of 5 live steps executed, 0 passed, 0 failed, 1 blocked prerequisite phase. No ignored artifacts were produced. No retries were made.

## Non-claims

No claim is made about verification cancel, mismatch, confirmation or persisted trust on the device. Existing host/fake-SDK proofs are unchanged and do not substitute for this result.

## To unblock

Dan provisions a disposable homeserver reachable from the Pixel (for example via `adb reverse`), two disposable accounts, an independent client, and Harbor logged in. Then re-queue MX-125 so the steps run serially on the exclusive device. Any defect found needs its own card.
