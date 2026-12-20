# MX-145: Pinned Matrix Search Coverage and Privacy Verification

Card `t_ff333167`, 2026-12-12. Product base `170baf4d9e06b54bb846b16524a22d25afdcb1aa`
(building on MX-144 `docs/reviews/matrix_whole_history_search_feasibility.md`).
Host-only inspection; no device, Matrix account, homeserver call, or real user
messages were used.

**Decision: NO-GO for promising or implementing whole-history or room-scoped
Matrix search on pinned `org.matrix.rustcomponents:sdk-android:26.08.05`.**
Exact binary-to-source provenance is established, and pinned source reveals
concrete scope, coverage, network-fallback, cancellation, and plaintext-logging
hazards. In addition, the pinned Android AAR native library cannot execute on
this macOS `arm64` host, so synthetic runtime verification of encrypted
indexing, missing keys, edits/redactions, restarts, and zero-network behavior
was **not** executed. Retain Harbor's loaded-message search (`ConnectorConversationSearchState`)
and keep the Matrix connector default-off (`harbor.matrixConnector.enabled=false`).

## 1. Artifact and Source Provenance (Observed)

Every link in the pin-to-source chain was verified directly on the host:

| Artifact / Ref | Verified Value / Digest | Correspondence Proof |
| --- | --- | --- |
| Gradle pin | `briar-android/build.gradle:8,300` -> `org.matrix.rustcomponents:sdk-android:26.08.05` | Matches `briar-android/witness.gradle:417` |
| Cached AAR | `sdk-android-26.08.05.aar` (`102,233,829` bytes) SHA-256 `89e78c7d457e522367f06d3145b58b67fb29ceffaa22d088e94240489a50ccd1` | Exact match to `witness.gradle:417` and Maven Central `sdk-android-26.08.05.module` |
| Maven companion sources | `sdk-android-26.08.05-sources.jar` SHA-256 `fcbca8fae462567bc6a7a1b700109801d6fb5e80857fc3d8109ea772cfd49eb5` | Declared in Maven Central `sdk-android-26.08.05.module` (`releaseSourcesElements-published`) |
| Kotlin binding repo tag | `matrix-org/matrix-rust-components-kotlin` tag `sdk-v26.08.05` (`68e07d1dd116de3afc6f765921e5d625d21ad376`, 2026-08-05) | `git hash-object` of `matrix_sdk_ffi.kt` (`df1d2bc4b2d210fa3391f26703daa2c567748e86`) and `matrix_sdk_ui.kt` (`69be5cf7466191ad3326949460064434cc086285`) from `sources.jar` match git tree blobs bit-for-bit |
| Pinned Rust SDK commit | `matrix-org/matrix-rust-sdk` commit `b629ba1e689fc45f588e485ee7aec901726cc2a8` | Recorded in `sdk-v26.08.05` commit message; short SHA `b629ba1e6` (`vergen-gitcl`) is embedded in all four AAR `libmatrix_sdk_ffi.so` ABIs |
| Compiled Rust feature flags | `matrix-sdk-ffi` Cargo dependency unconditionally enables `matrix-sdk/experimental-search` (`bindings/matrix-sdk-ffi/Cargo.toml:67`); `xtask/src/kotlin.rs:26-28` builds `full-sdk` with `sentry,experimental-x509-identity-verification` via profile `small-release-stripped` | Confirmed in `libmatrix_sdk_ffi.so`: `tantivy-0.26.1` paths, `event_cache::search_indexing`, 20 exported search/index UniFFI symbols across all 4 ABIs, and exact `file:line` tracing strings |

Binary-to-source verification inside `jni/arm64-v8a/libmatrix_sdk_ffi.so`:

- All 4 ABIs (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) are Android ELF
  shared libraries containing `b629ba1e6` and the exact same 20 exported
  search/index UniFFI symbols (11 `uniffi_matrix_sdk_ffi_fn_*` methods/vtables
  matching `UniffiLib` in `classes.jar` plus 9 `uniffi_matrix_sdk_ffi_checksum_*`
  functions matching `IntegrityCheckingUniffiLib` in `classes.jar`).
- Eight compiled tracing locations in `libmatrix_sdk_ffi.so` match
  `matrix-rust-sdk@b629ba1e689fc45f588e485ee7aec901726cc2a8` line-for-line:
  - `crates/matrix-sdk-search/src/index/mod.rs:193,232,234,308,363,421`
  - `crates/matrix-sdk/src/search_index/mod.rs:231,495`
  - Plus `crates/matrix-sdk/src/event_cache/tasks.rs:214` (`search_indexing_task`).

## 2. Host Synthetic Execution Experiment (Failed / Unsupported on Host)

Attempted to establish whether synthetic fixtures could execute against the
exact pinned native library on this macOS `arm64` host (`Darwin 25.5.0`, no
`rustc`, no `cargo`, no `emulator`; `check-phone-connection.sh` reported
`phone_connected: false`, `authorized_physical_devices: 0`):

1. **Direct JVM load of pinned AAR `.so` (failed, observed):** Compiled and ran
   a minimal Java probe calling `System.load(...)` on `jni/arm64-v8a/libmatrix_sdk_ffi.so`
   extracted from the cached `26.08.05` AAR under Android Studio's JBR. Observed
   failure:
   `java.lang.UnsatisfiedLinkError: ... dlopen(..., 0x0001): ... (slice is not valid mach-o file)`.
   All four packaged `.so` files are Linux/Android ELF shared objects, not macOS
   Mach-O `.dylib` binaries.
2. **JVM companion artifact check (unavailable, observed):** `HEAD` request to
   `https://repo1.maven.org/maven2/org/matrix/rustcomponents/sdk-jvm/26.08.05/sdk-jvm-26.08.05.pom`
   returned `HTTP/2 404`. No host-runnable `sdk-jvm:26.08.05` artifact is
   published on Maven Central.
3. **Source rebuild not attempted:** Neither `rustc` nor `cargo` is installed on
   the host, and a locally compiled macOS binary would still not be the shipped
   Android ELF artifact.

**Consequence:** Every behavioral finding in Sections 3–8 below is **static
artifact + pinned-source analysis**, not runtime execution proof. Runtime
behavior under real Android JNI/Bionic execution remains unverified.

## 3. Search Initialization and Index Backend (Pinned Source)

- **Backend:** Local per-room Tantivy `0.26.1` full-text index in
  `crates/matrix-sdk-search` (`RoomIndex` per room, `TANTIVY_INDEX_MEMORY_BUDGET = 50_000_000`
  bytes per `IndexWriter` in `crates/matrix-sdk-search/src/lib.rs:7`).
- **Store configuration API:** `ClientBuilder.withSearchIndexStore(path: String, password: String?)`
  exists in `classes.jar` (`ClientBuilder.class`) and `bindings/matrix-sdk-ffi/src/client_builder.rs:793-811`.
  - `password != null` -> `SearchIndexStoreKind::EncryptedDirectory(path, password)`.
  - `password == null` -> `SearchIndexStoreKind::UnencryptedDirectory(path)`.
  - Omitting `withSearchIndexStore` -> defaults to `SearchIndexStoreKind::InMemory`
    (`crates/matrix-sdk/src/client/builder/mod.rs:182`), which creates RAM-only
    Tantivy indexes (`Index::create_in_ram`) lost on process exit.
- **Indexing trigger:** `search_indexing_task` (`crates/matrix-sdk/src/event_cache/tasks.rs:491-555`)
  is spawned **only** when `client.event_cache().subscribe()` runs (invoked by
  `TimelineBuilder::build` or `RoomListService::new`, not by `ClientBuilder::build`
  alone). `Client` FFI does not expose a standalone `eventCache().subscribe()` call.
- **Current Harbor state (`ReflectiveMatrixHomeserverDiscoveryClient.kt:705-726,1280-1282`):**
  Harbor calls `ClientBuilder.sqliteStore(...)` and does **not** call
  `withSearchIndexStore(...)` or `client.searchService()`. However, because
  `experimental-search` is compiled into the pinned AAR and `room.timeline()`
  calls `TimelineBuilder::build` -> `event_cache.subscribe()`, opening a room
  timeline in Harbor can already spawn the in-memory `search_indexing_task`
  (source inference; not runtime-measured on device).

## 4. Room Scope (Pinned Source + Artifact Signatures)

- **Global-only FFI surface:** `javap` on `classes.jar` confirms `Client.searchService(): SearchService`
  is the only message-search entry point; `Room` exposes **no** message-search
  method, and `SearchService` exposes **no** room-ID or DM filter parameter.
- **Internal execution:** `SearchService::set_query` (`crates/matrix-sdk-ui/src/search_service.rs:139`)
  calls `self.client.search_messages(query).build_events()`. `GlobalSearchBuilder::new`
  (`crates/matrix-sdk/src/message_search.rs:208-211`) initializes the working set
  to **all** joined rooms (`RoomStateFilter::JOINED`), opens/creates a `RoomIndex`
  for every joined room, primes one score-descending stream per room, and merges
  results globally by BM25 relevance score in pages of `SEARCH_RESULTS_PAGE_SIZE = 100`.
- **Implication for single-room search:** Filtering `SearchServiceResult.Message.roomId`
  in Kotlin forces Tantivy queries across every joined room, materializes
  `TimelineItemContent` + `Profile` for unrelated rooms (including potential
  homeserver fetches; see Section 7), and gives no bound on how many global pages
  must be scanned to find matches in one room.

## 5. Pagination, Query Semantics, and Cancellation (Pinned Source)

- **Pagination flow (`crates/matrix-sdk-ui/src/search_service.rs:138-218`):**
  - `setQuery(query)` replaces the stream, clears the observable results list,
    resets `pagination_state` to `Idle { end_reached: false }`, and immediately
    loads page 1 via `paginate()`.
  - `paginate()` no-ops if `pagination_state` is `Loading` or `Idle { end_reached: true }`.
    Otherwise it transitions to `Loading`, pulls one page (up to 100 merged
    results), resolves each hit via `MessageResult::from_event`, appends resolved
    results, and returns to `Idle { end_reached: false }` — requiring an extra
    `paginate()` returning `None` to reach `Idle { end_reached: true }`.
  - Unresolvable rooms or unrenderable events are silently dropped (`continue`),
    so a page can append zero items while still reporting `end_reached = false`.
- **Query syntax (`crates/matrix-sdk-search/src/index/mod.rs:140,215` & `schema.rs:51-62`):**
  - Default search field is `body` (`TEXT`), tokenized by Tantivy's default
    tokenizer; schema also indexes `event_id` (`STORED | STRING`),
    `original_event_id` (`STRING`), `sender` (`STRING`), and `date` (seconds precision).
  - Raw user input is passed directly to `QueryParser::parse_query(query)?`:
    Tantivy syntax characters (unmatched quotes, `:` field prefixes, boolean
    operators) can trigger `QueryParserError` -> `ClientException` or target
    non-body schema fields (`sender:`, `event_id:`). Results are ordered by
    relevance score, not chronological timeline order.
- **Cancellation and blocking hazards:**
  - `SearchService` exposes no cancel method. `TaskHandle.cancel()` (`bindings/matrix-sdk-ffi/src/task_handle.rs:37-41`)
    only aborts listener-forwarding tasks returned by `subscribeToResults` /
    `subscribeToPaginationStateUpdates`.
  - Kotlin `uniffiRustCallAsync` (`matrix_sdk_ffi.kt:4971-4996`) does not register
    a `rust_future_cancel` callback; on coroutine cancellation its `finally` block
    calls `freeFunc(rustFuture)`, dropping the Rust future.
  - Because `SearchService::paginate()` sets `PaginationState::Loading` before
    awaiting `self.stream.lock().await` / `stream.next().await` with **no `Drop`
    guard**, cancelling a suspended `paginate()` or `setQuery()` can strand
    `pagination_state` in `Loading`, making subsequent `paginate()` calls no-op
    until another `setQuery()` resets state (source-derived; not runtime-tested).
  - `setQuery()` awaits `self.stream.lock().await` instead of aborting an
    in-flight `paginate()`.
  - All rooms share one `Arc<Mutex<HashMap<OwnedRoomId, RoomIndex>>>`
    (`crates/matrix-sdk/src/search_index/mod.rs:67`), and Tantivy `add_document`,
    `commit`, and `search` execute synchronously on async worker threads (marked
    `// TODO: This is blocking. Handle it.` in `writer.rs:36,45` and `index/mod.rs:176`).

## 6. Indexed Coverage and Known Gaps (Pinned Source)

- **What gets indexed (`crates/matrix-sdk/src/search_index/mod.rs:270-499`):**
  - Only events arriving as `Update::PushItems` or `Update::ReplaceItem` on
    `OwnedLinkedChunkId::Room(room_id)` via `linked_chunk_update_sender` **after**
    `event_cache().subscribe()` has run.
  - Supported event types: decrypted or plaintext `m.room.message` (`text`,
    `emote`, `notice`, `server_notice`, `location`, plus `filename` and optional
    `caption` for `image`/`video`/`audio`/`file`), `m.sticker` (`body`), and
    initial `PollStart` / `UnstablePollStart` (question + answers; poll edits are
    explicitly skipped).
  - Edits (`m.replace`) validate replacement rules via `RoomEventCache::find_event_with_relations`
    and replace documents by `original_event_id`; redactions remove documents or
    re-index the latest valid remaining edit.
- **Why whole-history coverage CANNOT be claimed:**
  1. **No automatic history crawl or backfill:** Enabling `withSearchIndexStore`
     does not index older server history or events already persisted in the
     SQLite event cache prior to subscription. Unpaginated history is never
     indexed unless explicitly paginated into the room event cache. (Even
     `enableAutomaticBackpagination()` is marked experimental and warned for
     large accounts, and does not provide whole-history completeness guarantees.)
  2. **Silent update loss on channel lag:** `linked_chunk_update_sender` is a
     128-slot `tokio::sync::broadcast::channel(128)` (`event_cache/mod.rs:246`).
     On `RecvError::Lagged(num_skipped)`, `search_indexing_task` logs a warning
     and drops the skipped updates with no resync or recovery (`tasks.rs:550-552`).
  3. **Unable-to-Decrypt (UTD) and late-key gaps:** `parse_timeline_event` skips
     `event.kind.is_utd()` (`search_index/mod.rs:469-471`). When `Redecryptor`
     later decrypts a UTD, `state.replace_event_at` (`caches/room/state.rs:708-729`)
     propagates a `ReplaceItem` update **only** if the event is currently in
     memory (`EventLocation::Memory`); if the event is only in SQLite
     (`EventLocation::Store`, e.g., after restart or `auto_shrink_linked_chunk`),
     it calls `save_events` (`state.rs:776-795`), which writes directly to SQLite
     without emitting `linked_chunk_update_sender` — so late-decrypted store-only
     events are never indexed.
  4. **Non-room linked chunks ignored:** `search_indexing_task` ignores non-room
     `OwnedLinkedChunkId` updates (threads, pinned, event-focused caches) unless
     the events also land in the room linked chunk (`tasks.rs:500-504`).
  5. **No completeness or coverage signal:** `SearchService` exposes no indexed
     event count, oldest indexed timestamp, gap indicator, UTD count, or
     indexing-idle status. `PaginationState::Idle { end_reached: true }` means
     only that the local index returned no more matches.

## 7. Persistence, Cleanup, and Hidden Network Fallback (Pinned Source)

- **On-disk layout (`crates/matrix-sdk-search/src/index/builder.rs:74,106`):**
  Per-room directories are created at `<search_index_path>/<room_id>/`.
  With `withSearchIndexStore(path, password)`, `EncryptedMmapDirectory` stores a
  per-room `seshat-index.key` alongside Tantivy segment/metadata/lock files.
- **No lifecycle cleanup API:**
  - `Client.clearCaches(syncService)` (`bindings/matrix-sdk-ffi/src/client.rs:2068-2125`)
    clears media cache, `event_cache().clear_all_rooms()`, and state store SQLite
    files, but **does not delete or clear the search index**.
  - `Update::Clear` and `Update::RemoveChunk` / `Update::RemoveItem` yield zero
    events in `RoomEventCacheLinkedChunkUpdate::events()` (`updates.rs:99-109`),
    so clearing or shrinking the event cache leaves stale documents in the search
    index.
  - Neither `Client.logout()` nor `Room.leave()` removes on-disk room search
    index directories. `EncryptedMmapDirectory::change_passphrase` is marked
    `#[allow(dead_code)]` and is not exposed over FFI.
  - Any host app enabling disk persistence would have to manage index directory
    deletion itself on logout/wipe/room-leave while guaranteeing no open
    `Client`/`RoomIndex` holds file handles or locks.
- **Hidden network fallback during search (`crates/matrix-sdk/src/message_search.rs:319`):**
  - `GlobalSearchBuilder::build_events()` resolves every Tantivy hit via
    `room.load_or_fetch_event(&event_id, None).await?`.
  - `Room::load_or_fetch_event` (`crates/matrix-sdk/src/room/mod.rs:824-841`)
    checks the local event cache first, then **falls back to `self.event(event_id, None)`**
    (a live homeserver HTTP request) if the event is missing locally (e.g., after
    `auto_shrink_linked_chunk`, `clear_caches`, or restart with persisted search
    index outliving cached events).
  - This means `SearchService` is **not** strictly offline-safe: a local query
    can trigger per-hit homeserver fetches, fail offline on cache misses, and
    reveal which specific event IDs matched a user's local search query to the
    homeserver. (`Profile::load` in `event_item/mod.rs:717-735` uses
    `room.get_member_no_sync`, avoiding a member sync call.)

## 8. Plaintext, Encryption-at-Rest, and Query Privacy (Pinned Source)

1. **CRITICAL — Decrypted message plaintext logged at `debug` level:**
   `RoomIndex::execute_impl` (`crates/matrix-sdk-search/src/index/mod.rs:308`,
   verified compiled into `libmatrix_sdk_ffi.so`) calls:
   `debug!("INDEX: executing {operation:?}");`
   `IndexableEvent` (`index/mod.rs:44-61`) derives `Debug` including its
   decrypted `body: String`, `sender`, `event_id`, `original_event_id`, and
   `timestamp`. Any tracing configuration that enables `debug` for
   `matrix_sdk_search` (or globally) will log decrypted message bodies in
   plaintext. `RoomIndex::commit_and_reload` (`index/mod.rs:193`) also logs
   event IDs at `debug`.
2. **Encryption-at-rest design (`crates/matrix-sdk-search/src/encrypted/`):**
   - When `password` is supplied (must be non-empty; empty passphrase errors),
     each room directory generates a random 32-byte `store_key`, wrapped in
     `seshat-index.key` with PBKDF2-HMAC-SHA512 (`PBKDF_COUNT = 10_000` in
     non-test builds, 16-byte random salt, 16-byte random IV, AES-256-CTR +
     HMAC-SHA256 over `version || iv || salt || ciphertext`).
   - `store_key` is expanded via HKDF-SHA512 into a 32-byte AES-256-CTR key and
     a 32-byte HMAC-SHA256 key (`encrypted_dir.rs:328-336`).
   - Tantivy file contents written via `open_write` / `atomic_write` are
     encrypted with AES-256-CTR (8-byte random nonce + 8-byte zero counter) and
     authenticated with trailing HMAC-SHA256 over the ciphertext (the leading IV
     is not included in the file MAC in `encrypted_stream.rs:79-105,226-243`).
   - **Plaintext metadata on disk:** Subdirectory names are raw plaintext Matrix
     room IDs (`<path>/<room_id>`), Tantivy filenames (`meta.json`, lock files,
     segment files) and approximate sizes remain visible, and empty lock files
     are unencrypted.
   - **Plaintext in memory:** `EncryptedMmapDirectory::open_read`
     (`encrypted_dir.rs:546-568`) decrypts the entire Tantivy file into an
     unzeroized heap `Vec<u8>` (`FileSlice::from(decrypted)`) on every read;
     `get_file_handle` delegates directly to unencrypted `mmap_dir.get_file_handle`.
   - `schema.rs:52-60` stores `event_id` (`STORED | STRING`) and indexes
     `body` (`TEXT` inverted index), `original_event_id`, `sender`, and `date`.
     While `body` is not marked `STORED`, an inverted index with positions
     reconstructs message terms/text if decrypted or stored with `password = null`.
3. **Query privacy:**
   - No Matrix server search endpoint (`/_matrix/client/v3/search`) is called by
     `SearchService`, `message_search.rs`, or `matrix-sdk-search`.
   - Static audit of all logging calls in `search_service.rs`, `message_search.rs`,
     `search_index/mod.rs`, and `matrix-sdk-search/src/` found **no** log
     statement printing the search query string itself (though an indirect leak
     exists via `load_or_fetch_event` network fallback when matched events are
     not in the local event cache, and Tantivy `QueryParserError` messages
     returned via `ClientException` may echo invalid query fragments if callers
     log exceptions).

## 9. Unknowns Remaining (Not Established on Host)

Because the pinned Android ELF native library could not be executed on macOS:

- Runtime behavior of `withSearchIndexStore(path, password)` + `SearchService`
  under Android Bionic/JNI (memory usage of `50 MB` writer budget + whole-file
  `Vec<u8>` decryption on low-RAM Android devices, file-lock contention, and
  cold-start latency across many rooms).
- Observed synthetic fixture proof for encrypted events, missing Megolm keys,
  edits, redactions, app restarts, offline mode (packet/request count = 0 when
  cache hits vs cache misses), and coroutine cancellation recovery.
- Whether `EncryptedMmapDirectory::get_file_handle` is ever invoked by Tantivy
  `0.26.1` during segment reads/merges on Android (which would read raw
  ciphertext instead of decrypted bytes).
- Whether Harbor's current `room.timeline()` usage triggers unintended RAM
  growth from the default `SearchIndexStoreKind::InMemory` background indexer
  on real Android sessions.

## 10. Reproducible Host Inspection Commands

Run from the workspace root (read-only; no account, device, or credentials):

```bash
# 1. Verify pinned AAR SHA-256 matches briar-android/witness.gradle:417
AAR=$(find ~/.gradle/caches/modules-2/files-2.1/org.matrix.rustcomponents/sdk-android/26.08.05 -name 'sdk-android-26.08.05.aar' | head -n 1)
shasum -a 256 "$AAR"

# 2. Inspect AAR contents and extract classes.jar + arm64-v8a .so to a temp dir
TMP=$(mktemp -d)
unzip -l "$AAR"
unzip -q "$AAR" classes.jar 'jni/*/libmatrix_sdk_ffi.so' -d "$TMP"

# 3. Verify JVM search/index signatures (no Room message search, global SearchService only)
JAVAP="/Applications/Android Studio.app/Contents/jbr/Contents/Home/bin/javap"
"$JAVAP" -cp "$TMP/classes.jar" org.matrix.rustcomponents.sdk.ClientBuilder | grep -i search
"$JAVAP" -cp "$TMP/classes.jar" org.matrix.rustcomponents.sdk.Client | grep -i search
"$JAVAP" -cp "$TMP/classes.jar" org.matrix.rustcomponents.sdk.Room | grep -i search || echo "none"
"$JAVAP" -cp "$TMP/classes.jar" org.matrix.rustcomponents.sdk.SearchService

# 4. Verify embedded git SHA, 20 exported search symbols, and compiled source:line markers
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
  so="$TMP/jni/$abi/libmatrix_sdk_ffi.so"
  echo "$abi git=$(strings "$so" | grep -o b629ba1e6 | head -n 1) syms=$(nm -D "$so" | grep -cE 'searchservice|with_search_index_store|client_search_service') $(file -b "$so")"
done
strings "$TMP/jni/arm64-v8a/libmatrix_sdk_ffi.so" | grep -oE '(crates|bindings)/[A-Za-z0-9_./-]*search[A-Za-z0-9_./-]*\.rs(:[0-9]+)?' | sort -u

# 5. Verify Maven Central metadata + sources.jar bit-exact match to tag sdk-v26.08.05
curl -sSfL https://repo1.maven.org/maven2/org/matrix/rustcomponents/sdk-android/26.08.05/sdk-android-26.08.05.module | grep -E 'sdk-android-26.08.05|sha256'
git ls-remote --tags https://github.com/matrix-org/matrix-rust-components-kotlin.git 'sdk-v26.08.05'
curl -sI https://repo1.maven.org/maven2/org/matrix/rustcomponents/sdk-jvm/26.08.05/sdk-jvm-26.08.05.pom | head -n 1
```

## 11. Gate for Any Future Follow-Up

Before proposing any Matrix search implementation beyond loaded-message search:

1. Require an Android-target (emulator or authorized physical device) synthetic
   harness testing encrypted events, missing keys, edits/redactions, restarts,
   offline/cache-miss behavior, and memory footprint — **or** upgrade to a
   newer `sdk-android` release only after verifying room-scoped search,
   cancellation safety, debug-log redaction, and explicit cleanup APIs.
2. Never promise whole-history coverage without explicit backfill progress and
   incomplete-coverage UX states distinguishing "no matches" from "unindexed
   history", "missing keys", and "offline/failed resolution".
3. Recheck live review headroom (`agent-tools/review_headroom.sh`) and preserve
   the 500-line review-fix reserve before any implementation slice. Preflight on
   this card reported `1943` insertions vs `7500` limit (`5557` headroom,
   `status: OK`, `phone_connected: false`).
