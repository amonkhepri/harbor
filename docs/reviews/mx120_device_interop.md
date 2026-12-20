# MX-120 Matrix Image Interoperability And Viewer Lifecycle: Device Evidence

- Task: `t_10f86920`
- Workspace HEAD / review base: `73d185b53dfc2c9794649b4c1986d4d8975c6294`
- Overall result: **BLOCKED at phase 0 (environment). This is not a pass.**
- Scope: evidence report only. No product code, tests or Java were changed.

## Environment audit

| Item | Observation |
| --- | --- |
| Physical device | 1 authorized device attached over adb (wireless); check-phone-connection reported `phone_connected: true` |
| Installed build | `org.briarproject.briar.android.debug`, versionName `1.5.17`, last updated 2026-12-06 13:09 (the process was running) |
| SDK pin | `org.matrix.rustcomponents:sdk-android:26.08.05` (as referenced in `briar-matrix/` sources) |
| Disposable homeserver | **Not reachable.** `GET http://127.0.0.1:8008/_matrix/client/versions` returned an empty response (no listener). No `synapse_homeserver` or `docker` on the host. |
| Independent Matrix client | **Not available.** No peer client or provisioned peer account on this host. Per the card, Dan provisions this environment. |
| Disposable accounts | Not verified. Credentials and secrets were deliberately not read. |

## Per-step result

| Phase | Result | Note |
| --- | --- | --- |
| 0. Disposable homeserver, accounts and independent client available | **BLOCKED** | Failed phase. See the audit above. |
| 1. Peer sends image, Harbor shows bounded thumbnail | NOT RUN | Depends on phase 0 |
| 2. Thumbnail opens full screen | NOT RUN | Depends on phase 0 |
| 3. Harbor sends one image back; peer verifies dimensions/hash | NOT RUN | Depends on phase 0 |
| 4. Rotate in full-screen viewer | NOT RUN | Depends on phase 0 |
| 5. Navigate back to the conversation | NOT RUN | Depends on phase 0 |

Sanitized counts: 0 of 5 live steps executed, 0 passed, 0 failed, 1 blocked prerequisite phase. No ignored artifacts were produced. No retries were made.

## Non-claims

No claim is made about image interoperability, viewer lifecycle on the device, file transfer, video playback or encrypted rooms. Existing host/fake-SDK proofs are unchanged and do not substitute for this device result.

## To unblock

Dan provisions a disposable homeserver reachable from the Pixel, for example via `adb reverse`, plus two disposable accounts, an independent client and a room with Harbor logged in. Then re-queue MX-120 so the five steps run serially on the exclusive device. Any defect found needs its own card.
