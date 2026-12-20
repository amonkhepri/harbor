# MX-144: Matrix whole-history search feasibility

Assessment at product commit `9584b459f5e78410a4ff6f004ce5aef75b45830d`;
inspection only, 2026-12-12. No account, server request, device, or runtime
search experiment was used. **Decision: do not promise whole-history search on
this evidence.** The pinned Android binding exposes a message search service,
but its coverage, storage and offline semantics in this exact artifact are not
established. A server-only search cannot meet the encrypted-room goal.

## Shipped behavior

- `briar-android/src/main/res/values/strings.xml:211` labels find as “Search
  loaded messages”. `ConnectorConversationSearchState.kt:46` searches the
  current message list using case-insensitive substring matching on text rows;
  pending and failed local echoes are excluded. Navigation wraps through matched
  stable IDs; refreshed rows recompute matches.
- `ConnectorConversationActivity.kt:334,1845` uses a limit of 50. Search older
  requires an active query, an eligible oldest loaded anchor and an older-message
  loader; it requests one page per action, merges by ID, and recomputes matches.
  It reports end, failure or expired session. It does not submit the query to
  Matrix or search all unloaded history.
- `briar-matrix/src/main/kotlin/org/briarproject/briar/matrix/ReflectiveMatrixHomeserverDiscoveryClient.kt:1267,1306`
  obtains a joined room timeline. Recent reads may request one backward page;
  older reads request a page and may paginate up to ten times to recover a lost
  anchor, returning at most the requested number of older mapped events. Failure
  or failure to locate the anchor returns null. An SDK end-of-history result is
  propagated only when the returned page includes all older mapped rows. This is
  bounded pagination, not evidence that every historical event is searchable.
- `briar-android/build.gradle:8,77,300` pins
  `org.matrix.rustcomponents:sdk-android:26.08.05`; the connector is default
  off. This assessment does not change that gate.

## Pinned binding evidence

Inspected the cached `sdk-android-26.08.05.aar` and its `classes.jar` using
Android Studio's bundled `javap`. The artifact's expected SHA-256 is recorded
in `briar-android/witness.gradle:417` as
`89e78c7d457e522367f06d3145b58b67fb29ceffaa22d088e94240489a50ccd1`.
The following are JVM signatures, not proof of native behavior:

- `Client.searchService(): SearchService` exists. `SearchService` is closeable
  and offers suspend `setQuery(String)`, `paginate()`, and
  `subscribeToResults(SearchServiceResultsListener)` returning a `TaskHandle`,
  plus `paginationState()` and `subscribeToPaginationStateUpdates(...)`.
- Result updates are delivered to a listener. `SearchServiceResult.Message`
  carries a room ID and `MessageSearchResult`; the latter exposes event ID,
  sender, profile, timeline content and timestamp. Thus the API has a plausible
  result identity for filtering to a room, but the inspected service signatures
  expose no room-filter argument. Filtering global results locally could require
  fetching many result pages and does not establish completeness.
- The inspected `Client` and `Room` public methods do not expose a separate
  message-search method; user and room-directory searches are different APIs.
  The AAR signature alone does not establish its native search backend, query
  syntax, ordering, initialization, lifecycle, index coverage or failure modes.

For context only, upstream's **matrix-sdk-ui 0.19.1** documentation describes a
[reactive search service](https://matrix-org.github.io/matrix-rust-sdk/matrix_sdk_ui/search_service/index.html)
using per-room message search, with `set_query` and paginated results. Its
[method documentation](https://matrix-org.github.io/matrix-rust-sdk/matrix_sdk_ui/search_service/struct.SearchService.html)
says a query resets results and loads the first page. These are newer upstream
docs, not verified behavioral documentation for Android `26.08.05`; the
[FFI changelog](https://github.com/matrix-org/matrix-rust-sdk/blob/main/bindings/matrix-sdk-ffi/CHANGELOG.md)
records breaking search API changes. Do not infer the pinned implementation or
feature configuration from current Rust docs.

## Coverage and limitations

The Matrix Client-Server specification v1.3 describes authenticated, rate-limited
[server search](https://spec.matrix.org/v1.3/client-server-api/#server-side-search)
with continuation tokens and visibility restrictions; it is an online request,
and a result count may be approximate. The specification's
[search-category description](https://spec.matrix.org/legacy/client_server/r0.3.0.html#room_events)
explicitly excludes end-to-end encrypted rooms. A homeserver cannot search
plaintext it cannot read. Server search therefore cannot alone deliver the
roadmap goal for encrypted rooms, and discloses the query to the server.

Loaded rows can be matched locally without issuing a search request, but this
inspection does not establish that older pagination succeeds offline or how much
cached history is available. Likewise, it does not establish whether the pinned
search service indexes decrypted events, searches offline, backfills unseen
history, persists an index, handles missing keys, edits and redactions, or
signals incomplete coverage. Even a local index could only cover accessible,
decryptable events it has indexed; history visibility, retention and missing
keys prevent an unconditional whole-history guarantee. Distinguish no matches
from incomplete coverage or failure in any future design.

## Smallest safe follow-up

Run a separate, bounded host-side compatibility investigation against the exact
AAR and matching upstream source/build provenance: determine backend and index
initialization, room scoping, query semantics, pagination and cancellation,
persistence and cleanup, privacy of stored plaintext and queries, and explicit
coverage/completeness signals. Use controlled synthetic fixtures for unencrypted
and encrypted events, missing keys, edits/redactions, restart and offline cases;
measure whether older uncached events become searchable and whether any network
traffic occurs. Record exact artifact/source correspondence and results before
proposing product behavior. If coverage cannot be established, retain the
loaded-message search and label any future partial results honestly. This is a
research follow-up, not authorization for indexing, server calls, UI changes or
an SDK upgrade in this card. Any later implementation must recheck live review
limits and preserve the 500-line review-fix reserve.
