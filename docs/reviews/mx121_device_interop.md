# MX-121 Matrix Redaction Propagation Between Clients: Device Evidence

- Task: `t_52a56e4e`
- Workspace HEAD / review base: `4f4ffcf214018353859f3028d58d74f8dfa0398e`
- Overall result: **BLOCKED at phase 0 (environment). This is not a pass.**
- Scope: evidence report only. No product code, tests or Java were changed.

## Environment audit

| Item | Observation |
| --- | --- |
| Physical device | 1 authorized device attached over adb (wireless); check-phone-connection reported `phone_connected: true` |
| Installed build | `org.briarproject.briar.android.debug`, versionName `1.5.17`, last updated 2026-12-06 13:09 |
| SDK pin | `org.matrix.rustcomponents:sdk-android:26.08.05` (as recorded for MX-120/MX-125; not re-derived) |
| Homeserver | A Synapse-compatible server (`server_version` 1.163.2) answers on host loopback `127.0.0.1:8008` (`/_matrix/client/versions` returned HTTP 200). Not previously reachable in MX-120/MX-125. |
| Device reachability | `adb reverse --list` is empty: the Pixel has no route to the host loopback homeserver. It was not changed, because nothing records that this server is the sanctioned disposable one. |
| Disposable accounts | **Not verified.** Credentials and secrets were deliberately not read, and no account was registered on the server. |
| Independent Matrix client | **Not available.** No peer client or provisioned peer account on this host. |
| Harbor logged in | Not verified. |

## Per-step result

| Phase | Result | Note |
| --- | --- | --- |
| 0. Disposable homeserver, two accounts, independent client and logged-in Harbor available | **BLOCKED** | Failed phase: no independent client or provisioned accounts; device has no homeserver route. |
| 1. Harbor deletes an owned text event; peer sees remote redaction | NOT RUN | Depends on phase 0 |
| 2. Harbor deletes an owned media event; peer sees remote redaction | NOT RUN | Depends on phase 0 |
| 3. Local placeholder shown after refresh | NOT RUN | Depends on phase 0 |
| 4. Local placeholder shown after app restart | NOT RUN | Depends on phase 0 |
| 5. Rejected deletion preserves the event | NOT RUN | Depends on phase 0 |

Sanitized counts: 0 of 5 live steps executed, 0 passed, 0 failed, 1 blocked prerequisite phase. No ignored artifacts were produced. No retries were made.

## Non-claims

No claim is made about redaction propagation, local placeholders after refresh or restart, or rejected-deletion behaviour on the device. Existing host/fake-SDK proofs are unchanged and do not substitute for this result.

## To unblock

Dan confirms the loopback server is the disposable homeserver, provisions two disposable accounts and an independent client, exposes the server to the Pixel (for example `adb reverse tcp:8008 tcp:8008`), and logs Harbor in. Then re-queue MX-121 so the steps run serially on the exclusive device. A rejected deletion needs a way to make the server refuse a redaction (for example a restricted power level for the Harbor account). Any defect found needs its own card.
