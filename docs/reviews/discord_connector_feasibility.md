# MX-142: Discord connector feasibility

Card `t_79288eb4`, cross-checked 2026-12-12. Product base `70e35d26d0ba8d4734cbe8e25d760f0b9b044c67`.
Docs-only, host-only research. No app or bot was registered, no token, sign-in,
self-bot, external message, emulator or live Discord API was used, and no code changed.
The required phone-connection helper checked device availability; no device proof was run. This
note does not authorize a connector rollout, a dependency, or a freeze exception.

**Result: conditional GO for a read-only, one-channel bot MVP.** A user-installed
message command is also plausible for manually selecting individual messages; it
is not background channel sync. Personal inbox or DM history import is a no-go
for this card. Neither option is authorized for rollout or live testing here.

## Method and evidence labels

Cross-checked the public pages below on 2026-12-12 (documentation only, no Discord
API calls):

- [Application resource](https://docs.discord.com/developers/resources/application)
- [Gateway](https://docs.discord.com/developers/events/gateway)
- [Application commands](https://docs.discord.com/developers/interactions/application-commands#message-commands),
  [Receiving interactions](https://docs.discord.com/developers/interactions/receiving-and-responding)
- [OAuth2](https://docs.discord.com/developers/topics/oauth2),
  [Rate limits](https://docs.discord.com/developers/topics/rate-limits),
  [Message resource](https://docs.discord.com/developers/resources/message),
  [Permissions](https://docs.discord.com/developers/topics/permissions),
  [Webhook resource](https://docs.discord.com/developers/resources/webhook)

Labels: **[Doc]** is stated on one of those pages, with the page named. **[Inf]**
is my inference from documented facts or from absence of documentation, and needs
confirmation before it drives a design. **[Open]** is unverified.

A secondary search summary claimed the Message Content review threshold was
"unique users, not 100 guilds". The Gateway page itself states both (see Intents
below), so the primary page was used and the discrepancy is recorded.

## Capability comparison

| | Guild-installed bot | User-installed app | OAuth2 user scopes only |
| --- | --- | --- | --- |
| Install | Member with `MANAGE_GUILD` authorizes `bot` (+ optional `applications.commands`) with a permissions integer. [Doc: Application, OAuth2] | The user authorizes `applications.commands` for their own account; no server permission needed. [Doc: Application] | Authorization code grant for the listed scopes. [Doc: OAuth2] |
| Read channel messages | Yes: Gateway `MESSAGE_CREATE` (`GUILD_MESSAGES` intent) and `GET /channels/{id}/messages`, needing `VIEW_CHANNEL` and `READ_MESSAGE_HISTORY`. [Doc: Gateway, Message] | A message context-menu command receives its selected target; the target is exempt from `MESSAGE_CONTENT`. [Doc: Commands, Gateway] No documented ambient channel history or feed from user installation alone. [Inf] | No. `messages.read` is for the local RPC server API only. `identify`, `guilds`, `connections`, `email` return profile or guild-list data. `dm_channels.read` is partner-only. [Doc: OAuth2] |
| Send | `POST /channels/{id}/messages` needs `SEND_MESSAGES`. [Doc: Message] | Interaction responses and follow-ups, bounded by the invoking user's permissions and context. [Doc: Application, Receiving interactions] | No. `webhook.incoming` mints a send-only webhook for one channel the user picks. [Doc: OAuth2, Webhook] Cannot read. [Inf] |
| Personal DMs | Only DMs with the bot itself. [Doc: Gateway, content exception] | Commands can be invoked in DMs and GDMs, giving the app only that invocation, not the inbox. [Doc: Application] | No read of DM content. |
| Backend needed | Gateway needs a long-lived WebSocket holding a bot token. REST polling needs only the token. [Doc/Inf] | Interactions arrive at a Discord-reachable HTTP endpoint or Gateway client; HTTP requests require signature verification. [Doc: Receiving interactions] An always-available service or user-managed relay is likely needed for reliable intake. [Inf] | A confidential client needs a server for the code exchange, though PKCE with `none` auth is allowed. [Doc: OAuth2] |
| Fit for "read one approved channel" | **Yes, subject to effective permissions** | Manual selection only, not sync | No |

Self-bots and user tokens: the OAuth2 page requires developers to refrain from
"automating standard user accounts (generally called self-bots) outside of the
OAuth2/bot API." [Doc: OAuth2] Any approach driving a personal account is
excluded from this card and recommended against.

## Permissions, intents and content

- Channel permissions [Doc: Message, Permissions]: read needs `VIEW_CHANNEL`, and
  without `READ_MESSAGE_HISTORY` "no messages will be returned". Sending needs
  `SEND_MESSAGES`. Denying `VIEW_CHANNEL` implicitly denies the rest on that channel.
  A zero-permission bot role does not remove inherited `@everyone` or other role
  grants. Effective permissions include guild roles and channel overwrites;
  `ADMINISTRATOR` bypasses overwrites. [Doc: Permissions]
- Standard intents (`GUILDS`, `GUILD_MESSAGES`) need no configuration. Privileged
  intents (`GUILD_PRESENCES`, `GUILD_MEMBERS`, `MESSAGE_CONTENT`) must be enabled in
  the Developer Portal. Passing one that is not enabled closes the connection with
  code 4014. [Doc: Gateway]
- `MESSAGE_CONTENT` gates `content`, `embeds`, `attachments`, `components` and
  `poll`. Without it those are empty, except for messages the app sent, DMs with the
  app, messages that mention the app, and the target of a message context-menu
  command. [Doc: Gateway, Message] Event metadata (ids, author, channel,
  timestamps) is still delivered. [Inf: only content-bearing fields are documented
  as stripped]
- Review threshold: apps under 10,000 users enable privileged intents by toggle;
  above that they need review and annual renewal. [Doc: Gateway "Privileged Intent
  Access Review"] The same page's intents section also says verification is
  "required for apps in 100+ guilds", so the page is internally inconsistent. A
  single-guild app is below the guild count but could exceed the user threshold
  in a large server. [Inf]
- Do not request `GUILD_MEMBERS` or `GUILD_PRESENCES`. Harbor does not need them.

## Rate limits

All [Doc: Rate limits, Gateway] unless noted. Rate limits "should not be hard
coded"; use response headers.

- REST: 50 requests per second per bot globally, plus per-route buckets reported in
  `X-RateLimit-*` headers. A 429 carries `retry_after` and `X-RateLimit-Scope`
  (`user`, `global` or `shared`).
- Invalid-request ceiling: about 10,000 invalid (401/403/429) requests per 10
  minutes triggers a temporary IP restriction; shared-scope 429s do not count. Stop calling after a 401 or 403, and do not
  reuse a webhook that returned 404.
- Gateway: 120 outbound events per connection per 60 seconds, with disconnect and
  possible API revocation for repeat offenders. Identify is limited by
  `max_concurrency` per 5 seconds, and 1,000 identifies per 24 hours resets the
  bot token and emails the owner.
- `GET /channels/{id}/messages` returns 1 to 100 messages (default 50), newest
  first, with mutually exclusive `before`, `after` and `around`. [Doc: Message]
- One channel polled with `after=<last id>` at a conservative interval is orders of
  magnitude under these limits. [Inf]

## Consent, revocation and operator burden

- A server member with `MANAGE_GUILD` authorizes installation; bots are visible
  to the server. [Doc: Application] This does not establish other members'
  consent. The administrator must disclose collection and establish appropriate
  approval before enabling it. [Inf]
- Revoking: kicking the bot or removing the app from the server ends guild access.
  Removing an allow overwrite may not revoke inherited access; verify effective permissions. Regenerating the bot token
  in the Developer Portal invalidates the credential. [Inf, standard portal
  behavior; not re-verified on the pages above]
- `POST /oauth2/token/revoke` revokes OAuth2 access and refresh tokens. It does not
  apply to a bot token. [Doc: OAuth2, scope of bot token is Inf]
- A bot that is not marked public can be added only by its owner. [Doc: OAuth2]
  A user-owned private app limits central credential concentration, but adds setup
  burden and does not guarantee exemption from Discord review. [Inf]
- Server-wide 2FA can require 2FA on the app owner when elevated permissions are
  requested. [Doc: OAuth2] The MVP requests none.
- Backend: not strictly required for read-only REST polling, since the user's own
  private bot token can be held by the app. Gateway streaming is better run from a
  user-managed relay than from a phone subject to Doze. [Inf] Whichever is chosen,
  the bot token is a credential that must live in platform secret storage, never in
  the repository, build config or logs.

## Recommendation: least-privilege MVP

Scope: one explicitly approved server channel, read-only, user-owned private bot.

1. The user creates a private (non-public) Discord application and bot, and adds it
   to one server they administer, with `bot` scope only and **permissions integer
   0** at server level.
2. The administrator configures effective permissions: allow `VIEW_CHANNEL` and
   `READ_MESSAGE_HISTORY` on the approved channel, deny access on every other
   channel, and deny sending on the approved channel. Audit inherited
   `@everyone`, roles, overwrites, categories, threads and future channels; a zero
   role alone is insufficient. Refuse setup if isolation cannot be verified or
   maintained. No `ADMINISTRATOR`, `applications.commands`, webhook, member or
   presence intents. [Inf: proposed safeguards from Permissions]
3. **Tier 0 (default): Message Content intent off.** Harbor sees only messages that
   mention the bot, plus metadata. A mention is not necessarily informed consent to copy; disclose the behavior
   and obtain appropriate approval before collection. [Inf] The mention-exception applies to the
   API as well as the Gateway [Doc: Gateway "across the APIs"]; confirm in the first
   mock-to-live step. [Open]
4. **Tier 1 (explicit second opt-in): Message Content intent on**; this is
   app-wide, not a per-channel intent. Permission isolation and Harbor filtering
   must restrict collection to the approved channel. The user must toggle it in the Developer Portal. Harbor shows that all
   posts in the channel, from all authors, will be read.
5. Transport: REST polling with `after` from the last seen id and honoring
   `retry_after`. A Gateway or relay is a later card with its own review.
6. Read-only at first. Sending needs a separate card adding `SEND_MESSAGES` on the
   same channel, and writing into a shared channel needs its own consent copy.
7. Default off behind a connector gate. A device-only polling design would send
   requests to Discord; any relay or other data destination needs separate review.
   Deletion and disconnect must remove Harbor copies and credentials; Discord-side
   revocation alone cannot delete previously copied data. [Inf]

**No-go, recorded as unsupported or out of policy:** personal DM or inbox import;
any user token, session capture or self-bot; background channel history from user installation alone; OAuth2 `messages.read`, `dm_channels.read` or `rpc`; a shared public Harbor
bot holding many users' tokens or channel access; reading a channel the approver
does not administer; `GUILD_MEMBERS`, `GUILD_PRESENCES`; and message-content
scraping for ranking, training or resale. Re-evaluate these boundaries only in a separately authorized task.

## Alternative: manual selection, not channel sync

[Doc] A message context-menu command returns the selected message in an
interaction; Gateway documents that target as a content-intent exception.
[Application commands](https://docs.discord.com/developers/interactions/application-commands#message-commands),
[Gateway](https://docs.discord.com/developers/events/gateway#message-content-intent).
[Inf] A user-installed “Save to Harbor” command may therefore copy a deliberately
selected message without an installed guild bot. It does not grant ambient history.
Availability and permission behavior in each context remain unverified. This card
excludes personal DMs even if Discord supports commands there.

[Inf] A later proposal could accept text only from the approved channel, disclose
that text is copied, label the source and link when valid, deduplicate by Harbor
user and Discord channel/message ID, and provide deletion. Identity binding,
interaction signature verification, service operation and consent require separate
design and approval. Removing an authorized app or revoking OAuth tokens ends the
relevant access; retained Harbor copies require their own deletion. OAuth token
revocation is documented in [OAuth2](https://docs.discord.com/developers/topics/oauth2);
user-install removal behavior should be verified before implementation. [Open]
Interactions have a three-second initial response deadline and 15-minute token
lifetime; interaction endpoints are outside the bot global rate limit. [Doc:
Receiving interactions, Rate limits]

## Mock-only follow-up test plan

Future Kotlin cards against a fake `DiscordTransport` with canned JSON and no
network, no token and no registration. Fixtures are synthetic.

1. **Message parsing:** a content-bearing message and a stripped one (empty
   `content`, populated metadata) parse correctly, and a Tier 0 fixture shows
   only the mention-exception content.
2. **Cursor:** `after` advances monotonically, a repeated poll adds no duplicates,
   an empty page keeps the cursor, and multiple full pages cannot skip messages.
3. **Rate limiting:** a mocked 429 with `retry_after` backs off and a `global`
   scope pauses all calls. Headers drive the delay, with no hard-coded constants.
4. **Auth and permission failures:** 401 and 403 stop polling, mark the connector
   needing re-consent, and are not retried (invalid-request ceiling).
5. **Channel scoping:** messages carrying any other `channel_id` are dropped, and
   the configured channel id is the only one ever requested.
6. **Revocation:** a revoked token or kicked bot yields a terminal state and wipes
   the stored credential reference.
7. **Gateway close codes (if a later card adds it):** 4014 maps to "intent not
   enabled" with an actionable message, and rate-limit disconnects do not
   reconnect-storm.
8. **Redaction:** logs, errors and fixtures never contain the token or message
   bodies.
9. **Manual selection alternative:** synthetic interactions verify target and
   approved channel match, identity binding, duplicate delivery, missing content
   or deleted targets, explicit copy disclosure, and deletion. Reject mismatches.
10. **Default-off gate:** no Discord class is constructed and no request attempted
   when the gate is off.

## Explicit boundaries

- No code, dependency, network experiment, registration, live Discord account, DM,
  token or external message was used or created for this card.
- No `secrets.properties`, `.env`, authentication file or raw user message was read.
- Any live proof (private test server, throwaway bot) is a separate,
  explicitly-approved card. It must use a dedicated test server, never a real
  community or a personal account.
- Items marked [Inf] and [Open] must be confirmed before they bind a design. The
  most important are mention-gated content over REST, token-revocation behavior,
  and whether the Gateway is ever needed.
- Harbor's review-headroom guidance applies. This card is docs-only and claims no
  freeze exception.
