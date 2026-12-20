# MX-122 Matrix Invitation Accept And Decline Interoperability: Device Evidence

- Task: `t_92106527`
- Workspace HEAD / review base: `1f8bb5fb1e9a0537a0e7c4b3458fdb1f332217d2`
- Overall result: **BLOCKED at phase 0 (environment). This is not a pass.**
- Scope: evidence report only. No product code, tests or Java were changed.

## Environment audit

| Item | Observation |
| --- | --- |
| Physical device | 1 authorized device attached over adb (wireless); check-phone-connection reported `phone_connected: true` |
| Installed build | `org.briarproject.briar.android.debug`, versionName `1.5.17`, last updated 2026-12-06 13:09 |
| SDK pin | `org.matrix.rustcomponents:sdk-android:26.08.05` (as recorded for MX-120; not re-derived) |
| Disposable homeserver | **Not reachable.** `GET http://127.0.0.1:8008/_matrix/client/versions` returned no response (curl code 000). No `synapse_homeserver` or `docker` on the host. |
| Independent Matrix client | **Not available.** No peer client or provisioned peer account on this host. |
| Disposable accounts | Not verified. Credentials and secrets were deliberately not read. |

## Per-step result

| Phase | Result | Note |
| --- | --- | --- |
| 0. Disposable homeserver, accounts and independent client available | **BLOCKED** | Failed phase. See the audit above. |
| 1. Independent client invites Harbor to disposable room A | NOT RUN | Depends on phase 0 |
| 2. Harbor accepts A; membership confirmed at independent client | NOT RUN | Depends on phase 0 |
| 3. Independent client invites Harbor to disposable room B | NOT RUN | Depends on phase 0 |
| 4. Harbor declines B; membership confirmed at independent client | NOT RUN | Depends on phase 0 |
| 5. Restart Harbor; inbox shows A joined and B absent | NOT RUN | Depends on phase 0 |
| 6. Accept or decline with network unavailable shows a failure and no false membership | NOT RUN | Depends on phase 0 |

Sanitized counts: 0 of 6 live steps executed, 0 passed, 0 failed, 1 blocked prerequisite phase. No ignored artifacts were produced. No retries were made.

## Non-claims

No claim is made about invitation accept/decline interoperability, restart persistence or offline failure behavior on the device. Existing host/fake-SDK proofs are unchanged and do not substitute for this result.

## To unblock

Dan provisions a disposable homeserver reachable from the Pixel (for example via `adb reverse`), two disposable accounts, an independent client, and Harbor logged in. Then re-queue MX-122 so the six steps run serially on the exclusive device. Any defect found needs its own card.
