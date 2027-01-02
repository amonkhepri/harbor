package org.briarproject.briar.matrix

import org.briarproject.briar.api.connector.ConnectorRoomDirectory
import org.briarproject.briar.api.connector.ConnectorReplyReference
import org.briarproject.briar.api.connector.ConnectorMessageReporter
import org.briarproject.briar.api.connector.ConnectorMessageReporter.ReportResult
import org.briarproject.briar.api.connector.ConnectorRoomInviter
import org.briarproject.briar.api.connector.ConnectorRoomInviter.InviteResult
import org.briarproject.briar.api.connector.ConnectorRoomMemberBanner
import org.briarproject.briar.api.connector.ConnectorRoomMemberRemover
import org.briarproject.briar.api.connector.ConnectorRoomMemberRemover.RemoveResult
import org.briarproject.briar.api.connector.ConnectorPinnedMessages
import org.briarproject.briar.api.connector.ConnectorPinnedMessages.PinResult
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomRenamer
import org.briarproject.briar.api.connector.ConnectorRoomRenamer.RenameResult
import org.briarproject.briar.api.connector.ConnectorRoomSuccessor
import org.briarproject.briar.api.connector.ConnectorRoomTopicEditor
import org.briarproject.briar.api.connector.ConnectorUserIgnorer
import org.briarproject.briar.api.connector.ConnectorUserIgnorer.IgnoreResult
import org.briarproject.briar.api.connector.ConnectorRoomNotifications.PreparedNotifications
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.HOMESERVER_DISCOVERY_FAILED
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.INVALID_CREDENTIALS
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.LOGIN_FAILED
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient.DiscoveryResult
import org.briarproject.briar.api.matrix.MatrixDeviceTrustState
import org.briarproject.briar.api.matrix.MatrixVerificationEmoji
import org.briarproject.briar.api.matrix.MatrixVerificationSessionHandle
import org.briarproject.briar.api.matrix.MatrixVerificationState
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorDirectChatStarter.PreparedDirectChat
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorFileDownloader.DownloadResult
import org.briarproject.briar.api.connector.ConnectorFileDownloader.FailureCause
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorImageSender
import org.briarproject.briar.api.connector.ConnectorMembershipChange
import org.briarproject.briar.api.connector.ConnectorReadMarker.PreparedMarkAllRead
import org.briarproject.briar.api.connector.ConnectorMessageReceiptState
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorPoll
import org.briarproject.briar.api.connector.ConnectorPollAnswer
import org.briarproject.briar.api.connector.ConnectorReactionSummary
import org.briarproject.briar.api.connector.ConnectorUnreadMarker.PreparedMarkUnread
import org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner.PreparedDecline
import org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter.PreparedAccept
import org.briarproject.briar.api.connector.ConnectorRoomLeaver.PreparedLeave
import org.briarproject.briar.api.connector.ConnectorRoomObserver.RoomSubscription
import org.briarproject.briar.api.connector.ConnectorTypingObserver.TypingSubscription
import org.briarproject.briar.api.connector.ConnectorTypingSender.PreparedTyping
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED

/**
 * Production [MatrixHomeserverDiscoveryClient], [MatrixLoginClient], [MatrixRoomSnapshotClient],
 * [MatrixMessageSnapshotClient], and [MatrixMessageSendClient] (text send MX-013, image send
 * MX-014, read marker MX-019) that invoke the pinned
 * `org.matrix.rustcomponents:sdk-android` `ClientBuilder.serverName(...).build()`
 * discovery path entirely over reflection, so `:briar-matrix` keeps zero
 * compile-time dependency on the SDK (see this module's `build.gradle` and
 * [MatrixHomeserverDiscoveryFailureMapper]'s docstring). Mirrors
 * `ReflectiveTelegramTdlibMessageClient`'s isolation approach for TDLib.
 * `build()` is a Kotlin suspend function; [buildClient] bridges its
 * `Continuation`-based bytecode signature to a blocking call so [discover]
 * itself stays synchronous per the interface contract. Discovery uses only a
 * temporary client; login retains its client until logout or close.
 *
 * Persistent login uses the pinned AAR's real shape:
 * `ClientBuilder.sqliteStore(SqliteStoreBuilder(dataPath, cachePath).passphrase(...))`,
 * not the nonexistent `ClientBuilder.sqlitePath`/`ClientBuilder.passphrase`.
 * `Client.session()` is non-nullable and only meaningful right after a
 * successful `login()`, so a fresh instance cannot detect a prior login by
 * calling it; instead a successful [login] serializes the SDK's `Session`
 * fields, AES-256-GCM-encrypts them under the store's own encryption key, and
 * writes them atomically (temp file + rename) into a sidecar file inside the
 * store directory. [restore] decrypts that sidecar and feeds the `Session`
 * back through the explicit `Client.restoreSession(Session, Continuation)`
 * API on a freshly built client pointed at the same store. Both [login] and
 * [restore] also install a direct `ClientSessionDelegate` (via
 * `ClientBuilder.setSessionDelegate`), so a token refresh
 * the SDK performs internally after either call drives the delegate's
 * `saveSessionInKeychain` callback and rewrites the same encrypted sidecar,
 * keeping persisted tokens current instead of frozen at login/restore time.
 */
class ReflectiveMatrixHomeserverDiscoveryClient(
	private val discoveryTimeoutMs: Long = 30_000L,
	private val sessionDelegateFactory: MatrixClientSessionDelegateFactory? = null,
	private val typingExecutor: Executor = Executors.newSingleThreadExecutor { task ->
		Thread(task, "matrix-typing").apply { isDaemon = true }
	},
	private val verificationTimerExecutor: ScheduledExecutorService =
		Executors.newSingleThreadScheduledExecutor { task ->
			Thread(task, "matrix-verification-timer").apply { isDaemon = true }
		},
) : MatrixHomeserverDiscoveryClient,
	MatrixLoginClient,
	MatrixRoomSnapshotClient,
	MatrixMessageSnapshotClient,
	MatrixMessageSendClient,
	MatrixFileDownloadClient,
	MatrixDeviceVerificationClient,
	MatrixProfileClient,
	ConnectorRoomInviter,
	ConnectorRoomRenamer,
	ConnectorRoomMemberRemover,
	ConnectorRoomMemberBanner,
	ConnectorRoomTopicEditor,
	ConnectorPinnedMessages,
	ConnectorRoomSuccessor,
	ConnectorRoomDirectory,
	ConnectorMessageReporter,
	ConnectorUserIgnorer {

	private var loginClient: Any? = null
	private val lifecycleLock = Any()
	private var activeGeneration: Any? = null
	private var activeStore: MatrixStoreConfiguration? = null

	@Volatile
	private var onSessionExpiredListener: (() -> Unit)? = null

	override fun setOnSessionExpiredListener(listener: (() -> Unit)?) {
		onSessionExpiredListener = listener
	}

	@Synchronized
	override fun currentUserId(): String? = try {
		loginClient
			?.let { it.javaClass.getMethod("userId").invoke(it) as? String }
			?.takeIf { it.isNotBlank() }
	} catch (_: Exception) {
		null
	}

	/** Signals an SDK unknown/missing-token result; never logs the throwable or token. */
	private fun handleSessionExpired() {
		synchronized(this) { directChatAttempts.clear() }
		onSessionExpiredListener?.invoke()
	}

	/**
	 * True only for SDK results proving the access token is no longer accepted
	 * (`M_UNKNOWN_TOKEN` / `M_MISSING_TOKEN`). Network, server and permission
	 * failures stay transient so they never force a reconnect.
	 */
	private fun isUnauthorized(throwable: Throwable): Boolean {
		val target = (throwable as? InvocationTargetException)?.targetException ?: throwable
		if (target is IOException || target is InterruptedException) return false
		if (hasExpiredTokenType(target)) return true
		val msg = target.message.orEmpty()
		return EXPIRED_TOKEN_CODES.any { msg.contains(it) }
	}

	/** Expiry proven by the SDK error type, kind or code alone, ignoring free-form text. */
	private fun hasExpiredTokenType(target: Throwable): Boolean {
		if (target.javaClass.simpleName in EXPIRED_TOKEN_NAMES) return true
		if (target.javaClass.simpleName == "MatrixApi") {
			try {
				val kind = target.javaClass.getMethod("getKind").invoke(target)
				if (kind?.javaClass?.simpleName in EXPIRED_TOKEN_NAMES) return true
				val code = target.javaClass.getMethod("getCode").invoke(target) as? String
				if (code in EXPIRED_TOKEN_CODES) return true
			} catch (_: ReflectiveOperationException) {
			}
		}
		return false
	}

	private val activeDownloadDirs = java.util.Collections.newSetFromMap(
		java.util.concurrent.ConcurrentHashMap<File, Boolean>(),
	)
	private val activeAttachmentRoots = java.util.Collections.newSetFromMap(
		java.util.concurrent.ConcurrentHashMap<File, Boolean>(),
	)
	private val activeDownloadAborts = java.util.Collections.newSetFromMap(
		java.util.concurrent.ConcurrentHashMap<() -> Unit, Boolean>(),
	)

	private fun abortActiveDownloads() {
		val hooks = synchronized(activeDownloadAborts) {
			val copy = ArrayList(activeDownloadAborts)
			activeDownloadAborts.clear()
			copy
		}
		for (hook in hooks) {
			runCatching { hook() }
		}
	}

	private fun normalizeUserId(userId: String): String? = userId.trim()
		.takeIf { it.matches(INVITE_ID_REGEX) }
		?.let { "${it.substringBefore(':')}:${it.substringAfter(':').lowercase(java.util.Locale.ROOT)}" }

	private var confirmed: Pair<Any, Set<String>>? = null // Guarded by lifecycleLock.

	private val ignoreListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

	override fun confirmedIgnored(): Set<String>? = synchronized(lifecycleLock) {
		confirmed?.takeIf { it.first === activeGeneration }?.second
	}

	override fun observeIgnored(listener: () -> Unit) =
		AutoCloseable { ignoreListeners.remove(listener) }.also { ignoreListeners.add(listener) }

	private fun confirm(generation: Any, ids: Set<String>) {
		val changed = synchronized(lifecycleLock) {
			if (activeGeneration !== generation) return
			val old = confirmedIgnored().orEmpty()
			confirmed = generation to ids
			ids != old
		}
		if (changed) ignoreListeners.forEach { it() }
	}

	private fun writeIgnored(client: Any, ids: List<String>) {
		val users = ids.joinToString(",") {
			"\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\":{}"
		}
		invokeUnit(
			client,
			"setAccountData",
			arrayOf(String::class.java, String::class.java),
			arrayOf("m.ignored_user_list", "{\"ignored_users\":{$users}}"),
		)
	}

	override fun prepareUserIgnore(): ConnectorUserIgnorer.PreparedUserIgnore? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : ConnectorUserIgnorer.PreparedUserIgnore {
			override fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }
			private fun readRaw(client: Any) =
				(invokeValue(client, "ignoredUsers", emptyArray(), emptyArray()) as? List<*>)
					?.mapNotNull { (it as? String)?.trim()?.takeIf(String::isNotEmpty) }
			override fun ignoredUsers(): Set<String>? =
				synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
					val client = loginClient?.takeIf { isCurrent() } ?: return@synchronized null
					runCatching { readRaw(client)?.mapNotNullTo(LinkedHashSet(), ::normalizeUserId) }
						.onFailure { e -> (e as? Exception)?.let { mapInviteError(it, ::isCurrent) } }
						.getOrNull()?.takeIf { isCurrent() }?.also { confirm(generation, it) }
				}
			override fun ignoreUser(userId: String) = update(userId, true)
			override fun unignoreUser(userId: String) = update(userId, false)
			private fun update(userId: String, ignore: Boolean): IgnoreResult =
				synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
					val client =
						loginClient?.takeIf { isCurrent() } ?: return@synchronized IgnoreResult.SESSION_LOST
					val id = normalizeUserId(userId) ?: return@synchronized IgnoreResult.FAILED
					try {
						val own = (client.javaClass.getMethod("userId").invoke(client) as? String)
							?.let(::normalizeUserId) ?: return@synchronized IgnoreResult.FAILED
						if (id == own) return@synchronized IgnoreResult.OWN_ACCOUNT
						val current = readRaw(client)
						if (!isCurrent()) return@synchronized IgnoreResult.SESSION_LOST
						current ?: return@synchronized IgnoreResult.FAILED
						val exact = current.firstOrNull { normalizeUserId(it) == id }
						val all = current.mapNotNullTo(LinkedHashSet(), ::normalizeUserId)
						confirm(generation, all)
						if (ignore == (exact != null)) {
							return@synchronized if (ignore) IgnoreResult.ALREADY_IGNORED else IgnoreResult.NOT_IGNORED
						}
						// Not ignoreUser/unignoreUser: they rebuild the list from the synced copy,
						// which lags, so a second change could undo the first.
						if (!isCurrent()) return@synchronized IgnoreResult.SESSION_LOST
						writeIgnored(
							client,
							if (ignore) {
								current + id
							} else {
								current.filterNot {
									normalizeUserId(it) ==
										id
								}
							},
						)
						val expected = if (ignore) all + id else all - id
						val persisted = ignoredUsers()
						if (!isCurrent()) return@synchronized IgnoreResult.SESSION_LOST
						when {
							persisted != expected -> IgnoreResult.FAILED
							ignore -> IgnoreResult.IGNORED
							else -> IgnoreResult.UNIGNORED
						}
					} catch (e: Exception) {
						when (mapInviteError(e, ::isCurrent)) {
							InviteResult.SESSION_LOST -> IgnoreResult.SESSION_LOST
							InviteResult.OFFLINE -> IgnoreResult.OFFLINE
							else -> IgnoreResult.FAILED
						}
					} catch (_: LinkageError) {
						IgnoreResult.FAILED
					}
				}
		}
	}

	override fun prepareRoomInvite(threadId: String): ConnectorRoomInviter.PreparedInvite? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : ConnectorRoomInviter.PreparedInvite {
			override fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }
			override fun invite(userId: String): InviteResult {
				if (!isCurrent()) return InviteResult.SESSION_LOST
				val value = normalizeUserId(userId) ?: return InviteResult.FAILED
				var room: Any? = null
				return try {
					room = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
						loginClient?.takeIf { isCurrent() }?.let {
							it.javaClass.getMethod("getRoom", String::class.java).invoke(it, threadId)
						}
					} ?: return if (isCurrent()) InviteResult.FAILED else InviteResult.SESSION_LOST
					val state = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
					if (state?.name != "JOINED") return InviteResult.FAILED
					if (!isCurrent()) return InviteResult.SESSION_LOST
					val strArg = arrayOf<Class<*>>(String::class.java)
					val member = try {
						invokeValue(room, "member", strArg, arrayOf(value))
					} catch (e: Exception) {
						if (e is InterruptedException || !isCurrent() || isUnauthorized(e)) throw e else null
					}
					if (!isCurrent()) return InviteResult.SESSION_LOST
					val existing = member?.let(::mapRoomMember)?.membership
					if (existing == ConnectorRoomMembers.Membership.JOINED) return InviteResult.ALREADY_MEMBER
					if (existing == ConnectorRoomMembers.Membership.INVITED) return InviteResult.ALREADY_INVITED
					invokeUnit(room, "inviteUserById", strArg, arrayOf(value))
					if (isCurrent()) InviteResult.INVITED else InviteResult.SESSION_LOST
				} catch (e: Exception) {
					mapInviteError(e, ::isCurrent)
				} catch (_: LinkageError) {
					InviteResult.FAILED
				} finally {
					closeQuietly(room)
				}
			}
		}
	}

	override fun prepareRoomRename(threadId: String): ConnectorRoomRenamer.PreparedRename? =
		prepareRoomWrite(threadId)

	override fun prepareTopicEdit(threadId: String): ConnectorRoomTopicEditor.PreparedTopicEdit? =
		prepareRoomWrite(threadId)

	override fun prepareMemberRemoval(threadId: String): ConnectorRoomMemberRemover.PreparedRemoval? =
		prepareRoomWrite(threadId)

	override fun prepareMemberBan(threadId: String): ConnectorRoomMemberBanner.PreparedBan? =
		prepareRoomWrite(threadId)

	private interface PreparedRoomWrite :
		ConnectorRoomMemberBanner.PreparedBan,
		ConnectorRoomMemberRemover.PreparedRemoval,
		ConnectorRoomRenamer.PreparedRename,
		ConnectorRoomTopicEditor.PreparedTopicEdit

	private fun prepareRoomWrite(threadId: String): PreparedRoomWrite? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : PreparedRoomWrite {
			override fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }
			override fun currentName(): String? = try {
				withGroupRoom { it.javaClass.getMethod("rawName").invoke(it) as? String ?: "" }
			} catch (e: Exception) {
				mapInviteError(e, ::isCurrent)
				null
			} catch (_: LinkageError) {
				null
			}

			override fun currentTopic(): String? = try {
				withGroupRoom { readTopic(it) ?: "" }
			} catch (e: Exception) {
				mapInviteError(e, ::isCurrent)
				null
			} catch (_: LinkageError) {
				null
			}

			override fun canRemove(): Boolean = runCatching { withGroupRoom { true } == true }
				.onFailure { if (it is Exception) mapInviteError(it, ::isCurrent) }
				.getOrDefault(false)

			override fun remove(userId: String): RemoveResult {
				val value = userId.trim() // IDs are case-sensitive; keep the roster's spelling.
				return expel { room ->
					val string = String::class.java
					val member = invokeValue(room, "member", arrayOf(string), arrayOf(value))
					// Kicking a banned user would lift the ban, so require a present member.
					if (member?.let(::mapRoomMember) == null) {
						RemoveResult.NOT_MEMBER
					} else if (!isCurrent()) {
						RemoveResult.SESSION_LOST
					} else {
						invokeUnit(room, "kickUser", arrayOf(string, string), arrayOf(value, null))
						RemoveResult.REMOVED
					}
				}
			}

			override fun canBan(): Boolean = runCatching {
				withGroupRoom { room ->
					val levels = invokeCloseableValue(
						room,
						"getPowerLevels",
						emptyArray(),
						emptyArray(),
						::destroyQuietly,
					)
					try {
						levels.javaClass.getMethod("canOwnUserBan").invoke(levels) == true
					} finally {
						destroyQuietly(levels)
					}
				} == true
			}.onFailure { if (it is Exception) mapInviteError(it, ::isCurrent) }
				.getOrDefault(false)

			// No presence check: someone who already left must still be bannable.
			override fun ban(userId: String): RemoveResult = expel { room ->
				val string = String::class.java
				invokeUnit(room, "banUser", arrayOf(string, string), arrayOf(userId.trim(), null))
				RemoveResult.REMOVED
			}

			private fun expel(action: (Any) -> RemoveResult): RemoveResult = try {
				val result = withGroupRoom(action)
				if (isCurrent()) result ?: RemoveResult.FAILED else RemoveResult.SESSION_LOST
			} catch (e: Exception) {
				when (mapInviteError(e, ::isCurrent)) {
					InviteResult.FORBIDDEN -> RemoveResult.FORBIDDEN
					InviteResult.OFFLINE -> RemoveResult.OFFLINE
					InviteResult.SESSION_LOST -> RemoveResult.SESSION_LOST
					else -> RemoveResult.FAILED
				}
			} catch (_: LinkageError) {
				RemoveResult.FAILED
			}

			override fun rename(name: String): RenameResult =
				write("setName", ConnectorRoomRenamer.normalizeName(name))

			override fun setTopic(topic: String): RenameResult =
				write("setTopic", ConnectorRoomTopicEditor.normalizeTopic(topic))

			private fun write(setter: String, value: String?): RenameResult {
				if (value == null) return RenameResult.FAILED
				return try {
					val written = withGroupRoom { room ->
						invokeUnit(room, setter, arrayOf(String::class.java), arrayOf(value))
						true
					}
					when {
						!isCurrent() -> RenameResult.SESSION_LOST
						written == true -> RenameResult.RENAMED
						else -> RenameResult.FAILED
					}
				} catch (e: Exception) {
					when (mapInviteError(e, ::isCurrent)) {
						InviteResult.FORBIDDEN -> RenameResult.FORBIDDEN
						InviteResult.OFFLINE -> RenameResult.OFFLINE
						InviteResult.SESSION_LOST -> RenameResult.SESSION_LOST
						else -> RenameResult.FAILED
					}
				} catch (_: LinkageError) {
					RenameResult.FAILED
				}
			}

			private fun <T> withGroupRoom(action: (Any) -> T): T? {
				var room: Any? = null
				try {
					room = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
						loginClient?.takeIf { isCurrent() }?.let {
							it.javaClass.getMethod("getRoom", String::class.java).invoke(it, threadId)
						}
					}
					val target = room ?: return null
					val state = target.javaClass.getMethod("membership").invoke(target) as? Enum<*>
					if (state?.name != "JOINED" || readDirectFlag(target) != false) return null
					return if (isCurrent()) action(target) else null
				} finally {
					closeQuietly(room)
				}
			}
		}
	}

	override fun prepareReport(threadId: String): ConnectorMessageReporter.PreparedReport? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : ConnectorMessageReporter.PreparedReport {
			override fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }
			override fun report(messageId: String, reason: String?): ReportResult {
				var room: Any? = null
				val result = try {
					room = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
						loginClient?.takeIf { isCurrent() }?.let {
							it.javaClass.getMethod("getRoom", String::class.java).invoke(it, threadId)
						}
					}
					val target = room
					if (target == null || !isCurrent()) {
						ReportResult.FAILED
					} else {
						// suspend Room.reportContent(eventId: String, reason: String?) (26.08.05)
						invokeUnit(
							target,
							"reportContent",
							arrayOf(String::class.java, String::class.java),
							arrayOf(messageId, reason),
						)
						ReportResult.SENT
					}
				} catch (e: InterruptedException) {
					Thread.currentThread().interrupt()
					ReportResult.FAILED
				} catch (e: Exception) {
					if (isCurrent() && isUnauthorized(e)) {
						handleSessionExpired()
						ReportResult.SESSION_LOST
					} else {
						ReportResult.FAILED
					}
				} catch (_: LinkageError) {
					ReportResult.FAILED
				} finally {
					closeQuietly(room)
				}
				// An expiry just signalled above must keep reporting the lost session.
				return if (isCurrent()) result else ReportResult.SESSION_LOST
			}
		}
	}

	private fun mapInviteError(e: Exception, isCurrent: () -> Boolean): InviteResult {
		if (e is InterruptedException) Thread.currentThread().interrupt()
		if (!isCurrent()) return InviteResult.SESSION_LOST
		if (e is InterruptedException) return InviteResult.FAILED
		val t = (e as? InvocationTargetException)?.targetException ?: e
		if (isUnauthorized(t)) return InviteResult.SESSION_LOST.also { handleSessionExpired() }
		fun prop(n: String) = runCatching { t.javaClass.getMethod(n).invoke(t) }.getOrNull()
		val kind = prop("getKind")?.javaClass?.simpleName
		val msg = "${t.message.orEmpty()} ${prop("getDetails") ?: ""}".lowercase(java.util.Locale.ROOT)
		return when {
			kind == "Forbidden" || prop("getCode") == "M_FORBIDDEN" || "m_forbidden" in msg ->
				InviteResult.FORBIDDEN
			t is IOException || t is DiscoveryAdapterFailure -> InviteResult.OFFLINE
			kind in setOf("ConnectionFailed", "ConnectionTimeout") ||
				OFFLINE_ERROR_REGEX.containsMatchIn(msg) -> InviteResult.OFFLINE
			else -> InviteResult.FAILED
		}
	}

	override fun prepareRoomMembers(roomId: String): ConnectorRoomMembers.PreparedMembers? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : ConnectorRoomMembers.PreparedMembers {
			override fun isCurrent() = synchronized(lifecycleLock) {
				activeGeneration === generation
			}

			override fun loadMembers(limit: Int): ConnectorRoomMembers.MemberPage? {
				if (!isCurrent() || Thread.currentThread().isInterrupted) return null
				if (limit <= 0) return ConnectorRoomMembers.MemberPage(emptyList(), false)
				val boundedLimit = limit.coerceAtMost(MAX_ROOM_MEMBERS_PAGE_SIZE)
				var room: Any? = null
				var iterator: Any? = null
				return try {
					room = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
						if (!isCurrent()) return@synchronized null
						val client = loginClient ?: return@synchronized null
						client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
					} ?: return null
					val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
					if (membership?.name != "JOINED" || !isCurrent()) return null
					iterator = invokeCloseableValue(
						room,
						"members",
						emptyArray(),
						emptyArray(),
						::closeQuietly,
					)
					if (!isCurrent()) return null
					readRoomMembersPage(iterator, boundedLimit, ::isCurrent)
				} catch (e: InterruptedException) {
					Thread.currentThread().interrupt()
					null
				} catch (e: Exception) {
					if (isCurrent() && isUnauthorized(e)) handleSessionExpired()
					null
				} catch (_: LinkageError) {
					null
				} finally {
					closeQuietly(iterator)
					closeQuietly(room)
				}
			}
		}
	}

	private fun readRoomMembersPage(
		iterator: Any,
		limit: Int,
		isCurrent: () -> Boolean,
	): ConnectorRoomMembers.MemberPage? {
		val nextChunk = iterator.javaClass.getMethod(
			MEMBERS_NEXT_CHUNK_METHOD_NAME,
			Int::class.javaPrimitiveType!!,
		)
		val members = ArrayList<ConnectorRoomMembers.Member>(limit)
		var hasMore = false
		var scanned = 0
		var lastChunkFull = false
		val maxScan = (limit + 1) * 4
		while (members.size <= limit && !hasMore && scanned < maxScan) {
			if (!isCurrent() || Thread.currentThread().isInterrupted) return null
			val requestSize = (limit + 1 - members.size).coerceAtLeast(1)
			val chunk = nextChunk.invoke(iterator, requestSize) as? List<*> ?: break
			if (chunk.isEmpty()) break
			scanned += chunk.size
			lastChunkFull = chunk.size >= requestSize
			for (raw in chunk) {
				val mapped = raw?.let(::mapRoomMember) ?: continue
				if (members.size < limit) {
					members.add(mapped)
				} else {
					hasMore = true
					break
				}
			}
			if (hasMore || !lastChunkFull) break
		}
		if (!hasMore && lastChunkFull && scanned >= maxScan) {
			if (!isCurrent() || Thread.currentThread().isInterrupted) return null
			if (!(nextChunk.invoke(iterator, 1) as? List<*>).isNullOrEmpty()) hasMore = true
		}
		if (!isCurrent() || Thread.currentThread().isInterrupted) return null
		return ConnectorRoomMembers.MemberPage(members, hasMore)
	}

	private fun mapRoomMember(raw: Any): ConnectorRoomMembers.Member? {
		val cls = raw.javaClass
		val userId = (cls.getMethod("getUserId").invoke(raw) as? String)?.trim()
			?.takeIf { it.isNotEmpty() } ?: return null
		val membershipObj = cls.getMethod("getMembership").invoke(raw) ?: return null
		val membership = when (membershipObj.javaClass.simpleName) {
			"Join" -> ConnectorRoomMembers.Membership.JOINED
			"Invite" -> ConnectorRoomMembers.Membership.INVITED
			else -> return null
		}
		val displayName = (cls.getMethod("getDisplayName").invoke(raw) as? String)
			?.let(::sanitizeMemberDisplayName)
		return ConnectorRoomMembers.Member(userId, displayName, membership, mapMemberRole(raw))
	}

	/** A role that can't be read must not drop the member from the roster. */
	private fun mapMemberRole(raw: Any): ConnectorRoomMembers.Role {
		val suggested = runCatching {
			raw.javaClass.getMethod("getSuggestedRoleForPowerLevel").invoke(raw) as? Enum<*>
		}.getOrNull()
		return when (suggested?.name) {
			"CREATOR", "ADMINISTRATOR" -> ConnectorRoomMembers.Role.ADMIN
			"MODERATOR" -> ConnectorRoomMembers.Role.MODERATOR
			else -> ConnectorRoomMembers.Role.MEMBER
		}
	}

	private fun sanitizeMemberDisplayName(raw: String): String? {
		val sb = StringBuilder(raw.length)
		var index = 0
		while (index < raw.length) {
			val point = raw.codePointAt(index)
			index += Character.charCount(point)
			when {
				Character.isWhitespace(point) || Character.isSpaceChar(point) -> {
					if (sb.isNotEmpty() && sb.last() != ' ') sb.append(' ')
				}
				Character.getType(point).toByte() !in
					listOf(Character.CONTROL, Character.FORMAT, Character.SURROGATE) ->
					sb.appendCodePoint(point)
			}
		}
		return sb.toString().trim().ifEmpty { null }
	}

	override fun preparePinnedMessages(threadId: String): ConnectorPinnedMessages.PreparedPinned? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : ConnectorPinnedMessages.PreparedPinned {
			override fun isCurrent() = synchronized(lifecycleLock) {
				activeGeneration === generation
			}

			override fun pinnedMessageIds(): List<String>? = pinState()?.pinnedIds

			override fun pinState(): ConnectorPinnedMessages.PinState? = try {
				withJoinedRoom(::readPinState)?.takeIf { isCurrent() }
			} catch (e: InterruptedException) {
				Thread.currentThread().interrupt()
				null
			} catch (e: Exception) {
				if (isCurrent() && isUnauthorized(e)) handleSessionExpired()
				null
			} catch (_: LinkageError) {
				null
			}

			override fun setPinned(messageId: String, pinned: Boolean): ConnectorPinnedMessages.PinResult {
				var timeline: Any? = null
				return try {
					val result = withJoinedRoom { room ->
						// Permission may have been withdrawn since the action was offered.
						if (readPinState(room).canPin) {
							val loaded = invokeCloseableValue(
								room,
								"timeline",
								emptyArray(),
								emptyArray(),
								::closeQuietly,
							)
							timeline = loaded
							if (!isCurrent()) return@withJoinedRoom PinResult.SESSION_LOST
							val changed = invokeValue(
								loaded,
								if (pinned) "pinEvent" else "unpinEvent",
								arrayOf(String::class.java),
								arrayOf(messageId),
							) as? Boolean
							changed?.let { if (it) PinResult.CHANGED else PinResult.UNCHANGED }
								?: PinResult.FAILED
						} else {
							PinResult.FORBIDDEN
						}
					}
					result ?: if (isCurrent()) PinResult.FAILED else PinResult.SESSION_LOST
				} catch (e: InterruptedException) {
					Thread.currentThread().interrupt()
					PinResult.FAILED
				} catch (e: Exception) {
					when (mapInviteError(e, ::isCurrent)) {
						InviteResult.FORBIDDEN -> PinResult.FORBIDDEN
						InviteResult.SESSION_LOST -> PinResult.SESSION_LOST
						else -> PinResult.FAILED
					}
				} catch (_: LinkageError) {
					PinResult.FAILED
				} finally {
					closeQuietly(timeline)
				}
			}

			private fun readPinState(room: Any): ConnectorPinnedMessages.PinState {
				val info =
					invokeCloseableValue(room, "roomInfo", emptyArray(), emptyArray(), ::destroyQuietly)
				try {
					val ids = info.javaClass.getMethod("getPinnedEventIds").invoke(info) as? List<*>
						?: throw SnapshotAdapterFailure()
					val levels = info.javaClass.getMethod("getPowerLevels").invoke(info)
					val canPin = levels?.javaClass?.getMethod("canOwnUserPinUnpin")?.invoke(levels)
					return ConnectorPinnedMessages.PinState(
						canPin == true,
						ids.filterIsInstance<String>().filter { it.isNotBlank() }.distinct(),
					)
				} finally {
					destroyQuietly(info)
				}
			}

			private fun <T> withJoinedRoom(action: (Any) -> T): T? {
				var room: Any? = null
				try {
					room = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
						loginClient?.takeIf { isCurrent() }?.let {
							it.javaClass.getMethod("getRoom", String::class.java).invoke(it, threadId)
						}
					}
					val target = room ?: return null
					val state = target.javaClass.getMethod("membership").invoke(target) as? Enum<*>
					if (state?.name != "JOINED" || !isCurrent()) return null
					return action(target)
				} finally {
					closeQuietly(room)
				}
			}
		}
	}

	override fun prepareRoomSuccessor(threadId: String): ConnectorRoomSuccessor.PreparedSuccessor? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : ConnectorRoomSuccessor.PreparedSuccessor {
			override fun isCurrent() = synchronized(lifecycleLock) {
				activeGeneration === generation
			}

			override fun successor(): ConnectorRoomSuccessor.Successor? {
				var room: Any? = null
				var info: Any? = null
				return try {
					val client = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
						loginClient.takeIf { isCurrent() }
					} ?: return null
					val getRoom = client.javaClass.getMethod("getRoom", String::class.java)
					room = getRoom.invoke(client, threadId) ?: return null
					if (!isJoined(room) || !isCurrent()) return null
					info = invokeCloseableValue(
						room,
						"roomInfo",
						emptyArray(),
						emptyArray(),
						::destroyQuietly,
					)
					val successor = info.javaClass.getMethod("getSuccessorRoom").invoke(info)
						?: return null
					val id = successor.javaClass.getMethod("getRoomId").invoke(successor) as? String
						?: return null
					// A malformed or unknown ID only means the replacement is not joined.
					val joined = runCatching {
						val next = getRoom.invoke(client, id)
						try {
							next != null && isJoined(next)
						} finally {
							closeQuietly(next)
						}
					}.getOrDefault(false)
					ConnectorRoomSuccessor.Successor(id, joined).takeIf { isCurrent() }
				} catch (e: InterruptedException) {
					Thread.currentThread().interrupt()
					null
				} catch (e: Exception) {
					if (isCurrent() && isUnauthorized(e)) handleSessionExpired()
					null
				} catch (_: LinkageError) {
					null
				} finally {
					destroyQuietly(info)
					closeQuietly(room)
				}
			}

			private fun isJoined(room: Any) =
				(room.javaClass.getMethod("membership").invoke(room) as? Enum<*>)?.name == "JOINED"
		}
	}

	override fun prepareRoomNotifications(roomId: String): PreparedNotifications? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : PreparedNotifications {
			override fun isCurrent() = synchronized(lifecycleLock) {
				activeGeneration === generation
			}
			override fun readMuted() = access(null)
			override fun setMuted(muted: Boolean) = access(muted)

			private fun access(muted: Boolean?): Boolean? =
				synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
					if (!isCurrent()) return@synchronized null
					val captured = loginClient ?: return@synchronized null
					var room: Any? = null
					var settings: Any? = null
					try {
						room = captured.javaClass.getMethod("getRoom", String::class.java)
							.invoke(captured, roomId) ?: return@synchronized null
						val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
						if (membership?.name != "JOINED") return@synchronized null
						val encrypted = invokeCloseableValue(room, "isEncrypted", emptyArray(), emptyArray(), {})
						val direct = invokeCloseableValue(room, "isDirect", emptyArray(), emptyArray(), {})
						settings = invokeCloseableValue(
							captured,
							"getNotificationSettings",
							emptyArray(),
							emptyArray(),
							::closeQuietly,
						)
						val types = arrayOf<Class<*>>(
							String::class.java,
							Boolean::class.javaPrimitiveType!!,
							Boolean::class.javaPrimitiveType!!,
						)
						val args = arrayOf<Any?>(roomId, encrypted, direct)
						if (muted == true) {
							val mode = Class.forName("org.matrix.rustcomponents.sdk.RoomNotificationMode")
							invokeUnit(
								settings,
								"setRoomNotificationMode",
								arrayOf(String::class.java, mode),
								arrayOf(roomId, mode.getField("MUTE").get(null)),
							)
						} else if (muted == false) {
							invokeUnit(settings, "unmuteRoom", types, args)
						}
						val confirmed = invokeCloseableValue(
							settings,
							"getRoomNotificationSettings",
							types,
							args,
							{},
						)
						if (!isCurrent()) return@synchronized null
						val mode = confirmed.javaClass.getMethod("getMode").invoke(confirmed) as? Enum<*>
						val confirmedMuted = when (mode?.name) {
							"MUTE" -> true
							"ALL_MESSAGES", "MENTIONS_AND_KEYWORDS_ONLY" -> false
							else -> null
						}
						// An acknowledged write is not proof that the requested mode took effect.
						if (muted != null && confirmedMuted != muted) null else confirmedMuted
					} catch (e: InterruptedException) {
						Thread.currentThread().interrupt()
						null
					} catch (e: Exception) {
						if (isUnauthorized(e)) handleSessionExpired()
						null
					} catch (_: LinkageError) {
						null
					} finally {
						closeQuietly(settings)
						closeQuietly(room)
					}
				}
		}
	}

	private class TypingLane {
		val queue = java.util.ArrayDeque<() -> Unit>()
		var busy = false
	}
	private val typingLanes = mutableMapOf<String, TypingLane>()
	private val activeRoomSubscriptions = mutableSetOf<RoomSubscription>()

	// MX-070: one SDK sync service shared by all live room subscriptions. It runs only while
	// at least one subscription is open (screen in the foreground), so backgrounding stops it
	// and returning to the foreground starts exactly one again. Not held under lifecycleLock.
	private val roomSyncLock = Any()
	private var roomSyncService: Any? = null
	private var roomSyncHolders = 0
	private val activeTypingSubscriptions = mutableSetOf<TypingSubscription>()
	private val activeVerificationSessions = mutableSetOf<MatrixVerificationSessionHandle>()
	private val inFlightReactions = java.util.Collections.synchronizedSet(mutableSetOf<String>())

	// Unlike invokeUnit, this lane waits for real native completion, not a timeout. A hung
	// operation cannot release a later stop/start out of order or block message sending.
	override fun prepareTyping(roomId: String): PreparedTyping? {
		val (generation, lane) = synchronized(lifecycleLock) {
			val generation = activeGeneration ?: return null
			generation to typingLanes.getOrPut(roomId) { TypingLane() }
		}
		return object : PreparedTyping {
			private val pendingStart = AtomicBoolean()
			override fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }
			override fun send(typing: Boolean, wanted: () -> Boolean) {
				if (typing && !pendingStart.compareAndSet(false, true)) return
				val submission = Runnable {
					lane.queue.add operation@{
						if (typing) pendingStart.set(false)
						var room: Any? = null
						val completed = AtomicBoolean()
						fun complete() {
							if (!completed.compareAndSet(false, true)) return
							closeQuietly(room)
							try {
								typingExecutor.execute {
									lane.busy = false
									drainTyping(lane)
								}
							} catch (_: RuntimeException) {
								// The room is closed. Only the executor may advance the lane.
							}
						}
						try {
							// Authorization takes its own lock; never call it under SDK locks.
							if (typing && !wanted()) return@operation complete()
							synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
								synchronized(lifecycleLock) {
									if (isCurrent()) {
										val client = loginClient
										room = client?.javaClass?.getMethod("getRoom", String::class.java)
											?.invoke(client, roomId)
									}
								}
							}
							val target = room
							val targetMembership = try {
								(target?.javaClass?.getMethod("membership")?.invoke(target) as? Enum<*>)?.name
							} catch (e: Exception) {
								null
							}
							if (target == null || targetMembership != "JOINED" || (typing && !wanted())) {
								complete()
							} else {
								synchronized(lifecycleLock) {
									if (!isCurrent()) {
										complete()
									} else {
										val continuation = object : Continuation<Unit> {
											override val context = EmptyCoroutineContext
											override fun resumeWith(result: Result<Unit>) = complete()
										}
										// SDK 26.08.05: fixed 4s expiry, 3s resend suppression.
										val result = target.javaClass.getMethod(
											"typingNotice",
											Boolean::class.javaPrimitiveType,
											Continuation::class.java,
										)
											.invoke(target, typing, continuation)
										if (result !== COROUTINE_SUSPENDED) complete()
									}
								}
							}
						} catch (e: Throwable) {
							complete()
						}
					}
					drainTyping(lane)
				}
				try {
					typingExecutor.execute(submission)
				} catch (_: RuntimeException) {
					if (typing) pendingStart.set(false)
				}
			}
		}
	}

	private fun drainTyping(lane: TypingLane) {
		if (lane.busy || lane.queue.isEmpty()) return
		lane.busy = true
		lane.queue.removeFirst().invoke()
	}

	override fun discover(serverName: String): DiscoveryResult {
		// `serverName(...)` and `inMemoryStore()` each return their own
		// AutoCloseable-backed `ClientBuilder` wrapper on the pinned SDK rather
		// than mutating the receiver in place, so every distinct wrapper the
		// chain produces is tracked here and closed once discovery is done.
		val builders = ArrayList<Any>(3)
		var client: Any? = null
		return try {
			val builderClass = Class.forName(CLIENT_BUILDER_CLASS_NAME)
			var builder = track(builders, builderClass.getConstructor().newInstance())
			builder = if (serverName.startsWith("http://", ignoreCase = true) ||
				serverName.startsWith("https://", ignoreCase = true)
			) {
				track(
					builders,
					builderClass.getMethod("homeserverUrl", String::class.java).invoke(builder, serverName),
				)
			} else {
				track(
					builders,
					builderClass.getMethod("serverName", String::class.java).invoke(builder, serverName),
				)
			}
			builder = track(builders, builderClass.getMethod("inMemoryStore").invoke(builder))
			client = buildClient(builder, builderClass)
			DiscoveryResult.Resolved(readHomeserverUrl(client))
		} catch (e: DiscoveryAdapterFailure) {
			DiscoveryResult.Failed(HOMESERVER_DISCOVERY_FAILED)
		} catch (e: InvocationTargetException) {
			DiscoveryResult.Failed(mapThrowable(e.targetException ?: e))
		} catch (e: ReflectiveOperationException) {
			DiscoveryResult.Failed(HOMESERVER_DISCOVERY_FAILED)
		} catch (e: LinkageError) {
			DiscoveryResult.Failed(HOMESERVER_DISCOVERY_FAILED)
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			DiscoveryResult.Failed(HOMESERVER_DISCOVERY_FAILED)
		} catch (e: Exception) {
			// The SDK's ClientBuildException subtypes surface here, either rethrown
			// synchronously by build() or delivered via the async Continuation below.
			DiscoveryResult.Failed(mapThrowable(e))
		} finally {
			closeQuietly(client)
			for (i in builders.indices.reversed()) closeQuietly(builders[i])
		}
	}

	private var lastLoginRetryAfterMs: Long? = null

	@Synchronized
	override fun loginRetryAfterMs(): Long? = lastLoginRetryAfterMs

	@Synchronized
	override fun login(
		homeserverUrl: String,
		username: String,
		password: String,
		storeConfiguration: MatrixStoreConfiguration?,
	): RecoverableErrorDetail {
		lastLoginRetryAfterMs = null
		val sessionGeneration = Any()
		beginGeneration(sessionGeneration)
		val builders = ArrayList<Any>(4)
		var client: Any? = null
		var success = false
		var claimedStore = false
		var failureDetail: RecoverableErrorDetail? = null
		return try {
			if (storeConfiguration != null) {
				claimStore(storeConfiguration)
				claimedStore = true
			}
			val builderClass = Class.forName(CLIENT_BUILDER_CLASS_NAME)
			var builder = track(builders, builderClass.getConstructor().newInstance())
			builder = track(
				builders,
				builderClass.getMethod("homeserverUrl", String::class.java).invoke(builder, homeserverUrl),
			)
			builder = track(builders, applyStore(builders, builder, builderClass, storeConfiguration))
			if (storeConfiguration != null) {
				builder =
					track(
						builders,
						installSessionDelegate(builder, builderClass, storeConfiguration, sessionGeneration),
					)
			}
			client = buildClient(builder, builderClass)
			invokeUnit(
				client,
				"login",
				arrayOf(String::class.java, String::class.java, String::class.java, String::class.java),
				arrayOf(username, password, DEVICE_NAME, null),
			)
			if (storeConfiguration != null) persistSession(client, storeConfiguration, sessionGeneration)
			activeStore = storeConfiguration
			loginClient = client
			client = null
			success = true
			NONE
		} catch (e: InvocationTargetException) {
			val target = e.targetException ?: e
			val mapped = mapLoginFailure(target)
			lastLoginRetryAfterMs = retryAfterMs(target, mapped)
			failureDetail = mapped
			mapped
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			LOGIN_FAILED
		} catch (e: ReflectiveOperationException) {
			LOGIN_FAILED
		} catch (e: LinkageError) {
			LOGIN_FAILED
		} catch (e: Exception) {
			val mapped = mapLoginFailure(e)
			lastLoginRetryAfterMs = retryAfterMs(e, mapped)
			failureDetail = mapped
			mapped
		} finally {
			if (!success) {
				synchronized(lifecycleLock) {
					if (activeGeneration === sessionGeneration) activeGeneration = null
					// Per Class D scope decision (MX-011): only a proven invalid/revoked
					// credential result deletes the sidecar. A transient/generic failure
					// (network, server error) must retain it rather than sign the user out.
					if (claimedStore && storeConfiguration != null && failureDetail == INVALID_CREDENTIALS) {
						sessionFile(storeConfiguration).delete()
					}
				}
			}
			closeQuietly(client)
			for (i in builders.indices.reversed()) closeQuietly(builders[i])
		}
	}

	/**
	 * Reads the `Session` persisted by a prior [login] into [storeConfiguration]'s
	 * sidecar file and feeds it back through `Client.restoreSession(Session,
	 * Continuation)` on a client freshly built against the same store. A missing
	 * sidecar file yields [MatrixLoginClient.RestoreResult.NotFound], not a
	 * failure; the store itself is not opened in that case. A store already opened in
	 * this process is quarantined until process exit, since close cannot prove quiescence;
	 * that surfaces as [MatrixLoginClient.RestoreResult.Failed] with `LOGIN_FAILED` (the
	 * same detail [login] reports for the identical collision), never [NotFound], so an
	 * intact on-disk session already claimed by this process is never mistaken for one
	 * that never existed.
	 */
	@Synchronized
	override fun restore(
		storeConfiguration: MatrixStoreConfiguration,
	): MatrixLoginClient.RestoreResult {
		val sessionGeneration = Any()
		beginGeneration(sessionGeneration)
		val file = sessionFile(storeConfiguration)
		if (!file.isFile) {
			synchronized(lifecycleLock) { activeGeneration = null }
			return MatrixLoginClient.RestoreResult.NotFound
		}
		val builders = ArrayList<Any>(4)
		var client: Any? = null
		var success = false
		var claimedStore = false
		var failureDetail: RecoverableErrorDetail? = null
		var savedHomeserverUrl: String? = null
		return try {
			val sessionClass = Class.forName(SESSION_CLASS_NAME)
			val session = readSessionFile(file, sessionClass, storeConfiguration)
			savedHomeserverUrl = sessionClass.getMethod("getHomeserverUrl").invoke(session) as? String
			claimStore(storeConfiguration)
			claimedStore = true
			val builderClass = Class.forName(CLIENT_BUILDER_CLASS_NAME)
			var builder = track(builders, builderClass.getConstructor().newInstance())
			builder = track(
				builders,
				builderClass.getMethod("homeserverUrl", String::class.java)
					.invoke(builder, savedHomeserverUrl),
			)
			builder = track(builders, applyStore(builders, builder, builderClass, storeConfiguration))
			builder =
				track(
					builders,
					installSessionDelegate(builder, builderClass, storeConfiguration, sessionGeneration),
				)
			client = buildClient(builder, builderClass)
			invokeUnit(client, "restoreSession", arrayOf(sessionClass), arrayOf(session))
			val homeserverUrl = readHomeserverUrl(client)
			activeStore = storeConfiguration
			loginClient = client
			client = null
			success = true
			MatrixLoginClient.RestoreResult.Restored(homeserverUrl)
		} catch (e: StoreAlreadyClaimedException) {
			failureDetail = LOGIN_FAILED
			MatrixLoginClient.RestoreResult.Failed(LOGIN_FAILED)
		} catch (e: DiscoveryAdapterFailure) {
			MatrixLoginClient.RestoreResult.NotFound
		} catch (e: InvocationTargetException) {
			val target = e.targetException ?: e
			val mapped = if (target.javaClass.simpleName == "MatrixApi" &&
				mapLoginFailure(target) == RecoverableErrorDetail.RATE_LIMITED
			) {
				RecoverableErrorDetail.RATE_LIMITED
			} else if (isUnauthorized(target)) {
				handleSessionExpired()
				RecoverableErrorDetail.SESSION_EXPIRED
			} else {
				mapThrowable(target)
			}
			failureDetail = mapped
			MatrixLoginClient.RestoreResult.Failed(mapped, savedHomeserverUrl, retryAfterMs(target, mapped))
		} catch (e: ReflectiveOperationException) {
			MatrixLoginClient.RestoreResult.NotFound
		} catch (e: LinkageError) {
			MatrixLoginClient.RestoreResult.NotFound
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			MatrixLoginClient.RestoreResult.NotFound
		} catch (e: IOException) {
			MatrixLoginClient.RestoreResult.NotFound
		} catch (e: Exception) {
			val mapped = mapLoginFailure(e)
			if (mapped != RecoverableErrorDetail.RATE_LIMITED) throw e
			failureDetail = mapped
			MatrixLoginClient.RestoreResult.Failed(mapped, savedHomeserverUrl, retryAfterMs(e, mapped))
		} finally {
			if (!success) {
				synchronized(lifecycleLock) {
					if (activeGeneration === sessionGeneration) activeGeneration = null
					// Per Class D scope decision (MX-011): only a proven invalid/revoked
					// credential result deletes the sidecar. A transient/generic failure
					// (network, server error) must retain it rather than sign the user out.
					if (claimedStore && failureDetail == INVALID_CREDENTIALS) file.delete()
				}
			}
			closeQuietly(client)
			for (i in builders.indices.reversed()) closeQuietly(builders[i])
		}
	}

	/**
	 * Applies [storeConfiguration] to [builder] via the real
	 * `ClientBuilder.sqliteStore(SqliteStoreBuilder)` API, tracking every closeable
	 * wrapper the chain returns.
	 */
	private fun applyStore(
		builders: MutableList<Any>,
		builder: Any,
		builderClass: Class<*>,
		storeConfiguration: MatrixStoreConfiguration?,
	): Any {
		if (storeConfiguration == null) {
			return builderClass.getMethod("inMemoryStore").invoke(builder)
		}
		val storeBuilderClass = Class.forName(SQLITE_STORE_BUILDER_CLASS_NAME)
		var storeBuilder = track(
			builders,
			storeBuilderClass.getConstructor(String::class.java, String::class.java)
				.newInstance(sqliteDataPath(storeConfiguration), sqliteCachePath(storeConfiguration)),
		)
		storeBuilder = track(
			builders,
			storeBuilderClass.getMethod("passphrase", String::class.java)
				.invoke(storeBuilder, encodeHex(storeConfiguration.copyEncryptionKey())),
		)
		return builderClass.getMethod("sqliteStore", storeBuilderClass).invoke(builder, storeBuilder)
	}

	private fun sqliteDataPath(storeConfiguration: MatrixStoreConfiguration): String =
		File(storeConfiguration.directory, "data").apply { mkdirs() }.absolutePath

	private fun sqliteCachePath(storeConfiguration: MatrixStoreConfiguration): String =
		File(storeConfiguration.directory, "cache").apply { mkdirs() }.absolutePath

	private fun encodeHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

	/** Reads [client]'s post-login `Session` and persists it to [store]'s sidecar file. */
	private fun persistSession(client: Any, store: MatrixStoreConfiguration, generation: Any) {
		val session = client.javaClass.getMethod("session").invoke(client)
		saveSession(session, store, generation)
	}

	// SDK getters may block or re-enter lifecycle methods. Only local I/O and generation
	// validation run under this lock; never call native code while holding it.
	private fun saveSession(session: Any, store: MatrixStoreConfiguration, generation: Any) {
		synchronized(lifecycleLock) { requireGeneration(generation) }
		val bytes = serializeSession(session)
		try {
			synchronized(lifecycleLock) {
				requireGeneration(generation)
				writeEncryptedAtomic(sessionFile(store), bytes, store)
			}
		} finally {
			bytes.fill(0)
		}
	}

	private fun requireGeneration(generation: Any) {
		if (activeGeneration !== generation) throw IOException("Stale delegate callback")
	}

	private fun beginGeneration(generation: Any) {
		val (detached, detachedTyping, detachedVerification) = synchronized(lifecycleLock) {
			activeGeneration = generation
			typingLanes.clear()
			Triple(detachRoomSubscriptions(), detachTypingSubscriptions(), detachVerificationSessions())
		}
		cancelRoomSubscriptions(detached)
		cancelTypingSubscriptions(detachedTyping)
		cancelVerificationSessions(detachedVerification)
		abortActiveDownloads()
		val previous = loginClient
		loginClient = null
		activeStore = null
		closeQuietly(previous)
	}

	private fun claimStore(store: MatrixStoreConfiguration) = synchronized(openedStores) {
		// A wrapper's close does not establish native quiescence. Keep the directory
		// quarantined until process exit, including failed builds and failed restores.
		if (!openedStores.add(store.directory.canonicalPath)) {
			throw StoreAlreadyClaimedException()
		}
	}

	/**
	 * Installs a direct `ClientSessionDelegate` on [builder] via the pinned SDK's
	 * `ClientBuilder.setSessionDelegate(ClientSessionDelegate)` so a later internal token
	 * refresh routes through `saveSessionInKeychain` and lands in the same encrypted sidecar
	 * [login]/[restore] write, instead of only ever persisting the token captured at login time.
	 */
	private fun installSessionDelegate(
		builder: Any,
		builderClass: Class<*>,
		storeConfiguration: MatrixStoreConfiguration,
		generation: Any,
	): Any {
		val delegateClass = Class.forName(SESSION_DELEGATE_CLASS_NAME)
		val factory = sessionDelegateFactory ?: Class.forName(SESSION_DELEGATE_FACTORY_CLASS_NAME)
			.getConstructor()
			.newInstance() as MatrixClientSessionDelegateFactory
		val delegate = factory.create(
			saveSession = { session -> saveSession(session, storeConfiguration, generation) },
			retrieveSession = {
				val bytes = synchronized(lifecycleLock) {
					requireGeneration(generation)
					readDecrypted(sessionFile(storeConfiguration), storeConfiguration)
				}
				try {
					val session = deserializeSession(bytes, Class.forName(SESSION_CLASS_NAME))
					synchronized(lifecycleLock) {
						requireGeneration(generation)
						session
					}
				} finally {
					bytes.fill(0)
				}
			},
		)
		return builderClass.getMethod("setSessionDelegate", delegateClass).invoke(builder, delegate)
	}

	/** Copies SDK fields outside the lifecycle lock; [saveSession] fences the encrypted commit. */
	private fun serializeSession(session: Any): ByteArray {
		val sessionClass = session.javaClass
		val accessToken = sessionClass.getMethod("getAccessToken").invoke(session) as String
		val refreshToken = sessionClass.getMethod("getRefreshToken").invoke(session) as String?
		val userId = sessionClass.getMethod("getUserId").invoke(session) as String
		val deviceId = sessionClass.getMethod("getDeviceId").invoke(session) as String
		val homeserverUrl = sessionClass.getMethod("getHomeserverUrl").invoke(session) as String
		val oauthData = sessionClass.getMethod("getOauthData").invoke(session) as String?
		val slidingSyncVersion = sessionClass.getMethod("getSlidingSyncVersion").invoke(session)
		val slidingSyncVersionName =
			slidingSyncVersion.javaClass.getMethod("name").invoke(slidingSyncVersion) as String
		val plaintext = ByteArrayOutputStream().also { buffer ->
			DataOutputStream(buffer).use { out ->
				out.writeUTF(accessToken)
				writeNullableUtf(out, refreshToken)
				out.writeUTF(userId)
				out.writeUTF(deviceId)
				out.writeUTF(homeserverUrl)
				writeNullableUtf(out, oauthData)
				out.writeUTF(slidingSyncVersionName)
			}
		}.toByteArray()
		return plaintext
	}

	private fun writeNullableUtf(out: DataOutputStream, value: String?) {
		out.writeBoolean(value != null)
		if (value != null) out.writeUTF(value)
	}

	private fun writeEncryptedAtomic(
		file: File,
		plaintext: ByteArray,
		storeConfiguration: MatrixStoreConfiguration,
	) {
		val key = storeConfiguration.copyEncryptionKey()
		try {
			val nonce = ByteArray(GCM_NONCE_LENGTH_BYTES).also { SecureRandom().nextBytes(it) }
			val cipher = Cipher.getInstance(AEAD_TRANSFORMATION)
			cipher.init(
				Cipher.ENCRYPT_MODE,
				SecretKeySpec(key, "AES"),
				GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce),
			)
			val ciphertext = cipher.doFinal(plaintext)
			file.parentFile?.mkdirs()
			val tempFile = File.createTempFile("session-", ".tmp", file.parentFile)
			try {
				tempFile.setReadable(false, false)
				tempFile.setWritable(false, false)
				tempFile.setReadable(true, true)
				tempFile.setWritable(true, true)
				tempFile.outputStream().use { out ->
					out.write(nonce)
					out.write(ciphertext)
				}
				// File.renameTo (POSIX rename(2) on Android/Linux) atomically replaces an
				// existing same-directory target, unlike java.nio.file.Files.move/ATOMIC_MOVE,
				// which the Android SDK marks available only since API 26; Harbor's minSdk is
				// 21 and briar-android's coreLibraryDesugaring has no dependencies to backport it.
				if (!tempFile.renameTo(file)) {
					throw IOException("failed to atomically replace session sidecar")
				}
			} finally {
				tempFile.delete()
			}
		} finally {
			key.fill(0)
		}
	}

	/** Reconstructs an SDK `Session` reflectively from [file], matching [serializeSession]'s layout. */
	private fun readSessionFile(
		file: File,
		sessionClass: Class<*>,
		storeConfiguration: MatrixStoreConfiguration,
	): Any {
		val plaintext = readDecrypted(file, storeConfiguration)
		return try {
			deserializeSession(plaintext, sessionClass)
		} finally {
			plaintext.fill(0)
		}
	}

	private fun deserializeSession(plaintext: ByteArray, sessionClass: Class<*>): Any =
		DataInputStream(ByteArrayInputStream(plaintext)).use { input ->
			val accessToken = input.readUTF()
			val refreshToken = readNullableUtf(input)
			val userId = input.readUTF()
			val deviceId = input.readUTF()
			val homeserverUrl = input.readUTF()
			val oauthData = readNullableUtf(input)
			val slidingSyncVersionName = input.readUTF()
			val slidingSyncVersionClass = sessionClass.getMethod("getSlidingSyncVersion").returnType
			val slidingSyncVersion = slidingSyncVersionClass.getMethod("valueOf", String::class.java)
				.invoke(null, slidingSyncVersionName)
			sessionClass.getConstructor(
				String::class.java,
				String::class.java,
				String::class.java,
				String::class.java,
				String::class.java,
				String::class.java,
				slidingSyncVersionClass,
			).newInstance(
				accessToken,
				refreshToken,
				userId,
				deviceId,
				homeserverUrl,
				oauthData,
				slidingSyncVersion,
			)
		}

	private fun readDecrypted(file: File, storeConfiguration: MatrixStoreConfiguration): ByteArray {
		val bytes = file.readBytes()
		if (bytes.size <= GCM_NONCE_LENGTH_BYTES) throw IOException("session sidecar too short")
		val nonce = bytes.copyOfRange(0, GCM_NONCE_LENGTH_BYTES)
		val ciphertext = bytes.copyOfRange(GCM_NONCE_LENGTH_BYTES, bytes.size)
		val key = storeConfiguration.copyEncryptionKey()
		return try {
			val cipher = Cipher.getInstance(AEAD_TRANSFORMATION)
			cipher.init(
				Cipher.DECRYPT_MODE,
				SecretKeySpec(key, "AES"),
				GCMParameterSpec(GCM_TAG_LENGTH_BITS, nonce),
			)
			cipher.doFinal(ciphertext)
		} catch (e: GeneralSecurityException) {
			// Wrong/rotated key, truncated ciphertext, or a tampered/corrupt sidecar all surface
			// here (including AEADBadTagException); restore()/readSessionFileOrThrow() only
			// handle IOException, not the wider GeneralSecurityException hierarchy.
			throw IOException("session sidecar failed to decrypt", e)
		} finally {
			key.fill(0)
		}
	}

	private fun readNullableUtf(input: DataInputStream): String? =
		if (input.readBoolean()) input.readUTF() else null

	private fun sessionFile(storeConfiguration: MatrixStoreConfiguration): File =
		File(storeConfiguration.directory, "session")

	/**
	 * Reads the retained client's joined, non-space rooms via the pinned AAR's
	 * synchronous `Client.rooms(): List<Room>`, filters to
	 * `Membership.JOINED`, sorts by room id for deterministic ordering (no
	 * timeline data is read at this slice), and closes every `Room` handle
	 * `rooms()` returns regardless of whether [limit] keeps it. Never logs
	 * room ids or names.
	 */
	@Synchronized
	override fun getJoinedRooms(limit: Int): List<MatrixRoomSnapshot> {
		val client = loginClient ?: return emptyList()
		var rooms = emptyList<Any>()
		return try {
			@Suppress("UNCHECKED_CAST")
			rooms = client.javaClass.getMethod("rooms").invoke(client) as List<Any>
			rooms.mapNotNull(::toJoinedRoomSnapshot)
				.sortedBy { it.roomId }
				.take(limit.coerceAtLeast(0))
		} catch (e: ClassCastException) {
			emptyList()
		} catch (e: InvocationTargetException) {
			if (isUnauthorized(e)) handleSessionExpired()
			emptyList()
		} catch (e: ReflectiveOperationException) {
			emptyList()
		} catch (e: LinkageError) {
			emptyList()
		} finally {
			rooms.forEach(::closeQuietly)
		}
	}

	@Synchronized
	override fun getInvitedRooms(limit: Int): List<MatrixRoomSnapshot> {
		val client = loginClient ?: return emptyList()
		var rooms = emptyList<Any>()
		return try {
			@Suppress("UNCHECKED_CAST")
			rooms = client.javaClass.getMethod("rooms").invoke(client) as List<Any>
			rooms.mapNotNull(::toInvitedRoomSnapshot)
				.sortedBy { it.roomId }
				.take(limit.coerceAtLeast(0))
		} catch (e: ClassCastException) {
			emptyList()
		} catch (e: InvocationTargetException) {
			if (isUnauthorized(e)) handleSessionExpired()
			emptyList()
		} catch (e: ReflectiveOperationException) {
			emptyList()
		} catch (e: LinkageError) {
			emptyList()
		} finally {
			rooms.forEach(::closeQuietly)
		}
	}

	@Synchronized
	override fun getRoomUnreadCount(roomId: String): Int? {
		val client = loginClient ?: return null
		var room: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
			room?.let { readJoinedInfo(it).unreadCount }
		} catch (e: ReflectiveOperationException) {
			null
		} catch (e: LinkageError) {
			null
		} finally {
			closeQuietly(room)
		}
	}

	@Synchronized
	override fun getRoomTopic(roomId: String): String? {
		val client = loginClient ?: return null
		var room: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
			room?.let(::readTopic)
		} catch (e: ReflectiveOperationException) {
			null
		} catch (e: LinkageError) {
			null
		} finally {
			closeQuietly(room)
		}
	}

	@Synchronized
	override fun getRoomCanonicalAlias(roomId: String): String? {
		val client = loginClient ?: return null
		var room: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
			room?.let(::readCanonicalAlias)
		} catch (e: ReflectiveOperationException) {
			null
		} catch (e: LinkageError) {
			null
		} finally {
			closeQuietly(room)
		}
	}

	@Synchronized
	override fun getRoomEncryption(roomId: String): Boolean? {
		val client = loginClient ?: return null
		var room: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
			room?.let(::readEncryptedFlag)
		} catch (e: ReflectiveOperationException) {
			null
		} catch (e: LinkageError) {
			null
		} finally {
			closeQuietly(room)
		}
	}

	@Synchronized
	override fun getRoomMemberCount(roomId: String): Int? {
		val client = loginClient ?: return null
		var room: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
			if (room != null && readDirectFlag(room) == false) readMemberCount(room) else null
		} catch (e: ReflectiveOperationException) {
			null
		} catch (e: LinkageError) {
			null
		} finally {
			closeQuietly(room)
		}
	}

	private fun readMemberCount(room: Any): Int? {
		var info: Any? = null
		return try {
			info = invokeCloseableValue(room, "roomInfo", emptyArray(), emptyArray(), ::destroyQuietly)
			readMemberCountFromInfo(info)
		} catch (e: Exception) {
			null
		} catch (e: LinkageError) {
			null
		} finally {
			destroyQuietly(info)
		}
	}

	private fun readMemberCountFromInfo(info: Any): Int? = try {
		val count = info.javaClass.getMethod("getJoinedMembersCount-s-VKNKU").invoke(info) as? Number
		count?.toLong()?.takeIf { it >= 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
	} catch (e: ReflectiveOperationException) {
		null
	} catch (e: LinkageError) {
		null
	}

	private fun toJoinedRoomSnapshot(room: Any): MatrixRoomSnapshot? = try {
		val roomClass = room.javaClass
		val isSpace = roomClass.getMethod("isSpace").invoke(room) as Boolean
		val membership = roomClass.getMethod("membership").invoke(room)
		val isJoined = (membership as? Enum<*>)?.name == "JOINED"
		if (isSpace || !isJoined) {
			null
		} else {
			val id = roomClass.getMethod("id").invoke(room) as String
			val displayName = (roomClass.getMethod("displayName").invoke(room) as? String)
				?.takeIf { it.isNotEmpty() } ?: id
			val info = readJoinedInfo(room)
			MatrixRoomSnapshot(
				id,
				displayName,
				info.unreadCount,
				info.isMarkedUnread,
				readTopic(room),
				isDirect = readDirectFlag(room),
				isEncrypted = readEncryptedFlag(room),
				memberCount = info.memberCount,
				canonicalAlias = readCanonicalAlias(room),
				isFavourite = info.isFavourite,
				unreadMentionCount = info.unreadMentionCount,
			)
		}
	} catch (e: InvocationTargetException) {
		null
	} catch (e: ReflectiveOperationException) {
		null
	} catch (e: LinkageError) {
		null
	}

	private fun toInvitedRoomSnapshot(room: Any): MatrixRoomSnapshot? = try {
		val roomClass = room.javaClass
		val isSpace = roomClass.getMethod("isSpace").invoke(room) as Boolean
		val membership = roomClass.getMethod("membership").invoke(room)
		val isInvited = (membership as? Enum<*>)?.name == "INVITED"
		if (isSpace || !isInvited) {
			null
		} else {
			val id = roomClass.getMethod("id").invoke(room) as String
			val displayName = (roomClass.getMethod("displayName").invoke(room) as? String)
				?.takeIf { it.isNotEmpty() } ?: id
			MatrixRoomSnapshot(
				roomId = id,
				displayName = displayName,
				unreadCount = null,
				isMarkedUnread = null,
				topic = readTopic(room),
				isInvited = true,
				isDirect = readDirectFlag(room),
				isEncrypted = readEncryptedFlag(room),
				memberCount = readMemberCount(room),
				canonicalAlias = readCanonicalAlias(room),
			)
		}
	} catch (e: InvocationTargetException) {
		null
	} catch (e: ReflectiveOperationException) {
		null
	} catch (e: LinkageError) {
		null
	}

	private fun readDirectFlag(room: Any): Boolean? = try {
		invokeCloseableValue(room, "isDirect", emptyArray(), emptyArray(), {}) as? Boolean
	} catch (e: Exception) {
		null
	} catch (e: LinkageError) {
		null
	}

	/** Maps the SDK's tri-state encryption state; UNKNOWN or an unreadable state stays null. */
	private fun readEncryptedFlag(room: Any): Boolean? = try {
		when ((room.javaClass.getMethod("encryptionState").invoke(room) as? Enum<*>)?.name) {
			"ENCRYPTED" -> true
			"NOT_ENCRYPTED" -> false
			else -> null
		}
	} catch (e: ReflectiveOperationException) {
		null
	} catch (e: LinkageError) {
		null
	}

	private fun readTopic(room: Any): String? = try {
		room.javaClass.getMethod("topic").invoke(room) as? String
	} catch (e: ReflectiveOperationException) {
		null
	} catch (e: LinkageError) {
		null
	}

	private fun readCanonicalAlias(room: Any): String? = try {
		room.javaClass.getMethod("canonicalAlias").invoke(room) as? String
	} catch (e: ReflectiveOperationException) {
		null
	} catch (e: LinkageError) {
		null
	}

	/** Like the message count, an unsigned value with the sign bit set maps to null. */
	private fun readUnreadMentionCount(info: Any): Int? = try {
		val count = info.javaClass.getMethod("getNumUnreadMentions-s-VKNKU").invoke(info) as? Number
		count?.toLong()?.takeIf { it >= 0 }?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
	} catch (e: ReflectiveOperationException) {
		null
	} catch (e: LinkageError) {
		null
	}

	private class JoinedInfo(
		val unreadCount: Int? = null,
		val isMarkedUnread: Boolean? = null,
		val memberCount: Int? = null,
		val isFavourite: Boolean? = null,
		val unreadMentionCount: Int? = null,
	)

	private fun readJoinedInfo(room: Any): JoinedInfo {
		var roomInfo: Any? = null
		return try {
			roomInfo = invokeCloseableValue(
				target = room,
				methodName = "roomInfo",
				parameterTypes = emptyArray(),
				arguments = emptyArray(),
				abandon = ::destroyQuietly,
			)
			val method = roomInfo.javaClass.getMethod("getNumUnreadMessages-s-VKNKU")
			val unread = method.invoke(roomInfo) as? Number
			// getNumUnreadMessages-s-VKNKU returns an unsigned ULong whose underlying
			// primitive is boxed as a signed Long by reflection: a raw value with the
			// sign bit set is not a confirmed zero, so it must map to null, not be
			// clamped into the valid range.
			val count = unread?.toLong()?.takeIf { it >= 0 }
				?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
			JoinedInfo(
				count,
				roomInfo.javaClass.getMethod("isMarkedUnread").invoke(roomInfo) as? Boolean,
				readMemberCountFromInfo(roomInfo),
				roomInfo.javaClass.getMethod("isFavourite").invoke(roomInfo) as? Boolean,
				readUnreadMentionCount(roomInfo),
			)
		} catch (e: Exception) {
			JoinedInfo()
		} catch (e: LinkageError) {
			JoinedInfo()
		} finally {
			destroyQuietly(roomInfo)
		}
	}

	/**
	 * Reads a bounded timeline snapshot from the retained client, requesting at most one backward
	 * page when the initial mapped snapshot is shorter than [limit]. Timeline listeners own the
	 * delivered diffs, so each callback maps all plain fields before destroying its diffs; the
	 * retained SDK client is never closed here.
	 */
	@Synchronized
	override fun getRecentMessages(roomId: String, limit: Int): List<MatrixMessageSnapshot>? {
		if (limit <= 0) return emptyList()
		val client = loginClient ?: return null
		var initialSnapshot: List<MatrixMessageSnapshot>? = null
		var room: Any? = null
		var timeline: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
				?: throw SnapshotAdapterFailure()
			val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
			if (membership?.name != "JOINED") {
				return null
			}
			val loadedTimeline =
				invokeCloseableValue(room, "timeline", emptyArray(), emptyArray(), ::closeQuietly)
			timeline = loadedTimeline
			val listenerClass = Class.forName(TIMELINE_LISTENER_CLASS_NAME)
			val initialEvents = deduplicateSnapshots(
				readTimelineSnapshot(loadedTimeline, listenerClass),
			)
			initialSnapshot = initialEvents.takeIf { it.isNotEmpty() }
			val messageCount = initialEvents.count { it.type.isMessage }
			if (messageCount >= limit) return takeRecent(initialEvents, limit)
			val remaining = (limit - messageCount).coerceAtMost(MAX_UNSIGNED_SHORT)
			invokeUnit(
				loadedTimeline,
				PAGINATE_BACKWARDS_METHOD_NAME,
				arrayOf(Short::class.javaPrimitiveType ?: throw SnapshotAdapterFailure()),
				arrayOf(remaining.toShort()),
			)
			takeRecent(
				deduplicateSnapshots(readTimelineSnapshot(loadedTimeline, listenerClass)),
				limit,
			)
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			initialSnapshot
		} catch (e: Exception) {
			if (isUnauthorized(e)) handleSessionExpired()
			initialSnapshot
		} catch (e: LinkageError) {
			initialSnapshot
		} finally {
			closeQuietly(timeline)
			closeQuietly(room)
		}
	}

	@Synchronized
	override fun loadOlderMessages(
		roomId: String,
		beforeMessageId: String,
		limit: Int,
	): MatrixOlderMessagePage? {
		if (limit <= 0) return null
		val client = loginClient ?: return null
		var room: Any? = null
		var timeline: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
				?: throw SnapshotAdapterFailure()
			val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
			if (membership?.name != "JOINED") return null
			val loadedTimeline =
				invokeCloseableValue(room, "timeline", emptyArray(), emptyArray(), ::closeQuietly)
			timeline = loadedTimeline
			val listenerClass = Class.forName(TIMELINE_LISTENER_CLASS_NAME)
			val initial = deduplicateSnapshots(readTimelineSnapshot(loadedTimeline, listenerClass))
			val anchorInitiallyPresent = initial.any { it.eventId == beforeMessageId }
			var reachedStart: Boolean
			var steps = 0
			// Always request a page, then continue if a fresh timeline has lost the anchor.
			do {
				reachedStart = invokeValue(
					loadedTimeline,
					PAGINATE_BACKWARDS_METHOD_NAME,
					arrayOf(Short::class.javaPrimitiveType ?: throw SnapshotAdapterFailure()),
					arrayOf(limit.coerceAtMost(MAX_UNSIGNED_SHORT).toShort()),
				) as? Boolean ?: throw SnapshotAdapterFailure()
				steps++
				val snapshot = deduplicateSnapshots(readTimelineSnapshot(loadedTimeline, listenerClass))
				val anchorIndex = snapshot.indexOfFirst { it.eventId == beforeMessageId }
				if (anchorIndex >= 0 && (anchorInitiallyPresent || anchorIndex > 0 || reachedStart)) {
					val older = snapshot.take(anchorIndex)
					val page = takeRecent(older, limit)
					return MatrixOlderMessagePage(page, reachedStart && page.size == older.size)
				}
			} while (!reachedStart && steps < MAX_OLDER_PAGINATION_STEPS)
			null
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			null
		} catch (e: Exception) {
			if (isUnauthorized(e)) handleSessionExpired()
			null
		} catch (e: LinkageError) {
			null
		} finally {
			closeQuietly(timeline)
			closeQuietly(room)
		}
	}

	/**
	 * Sends [text] as a plain-text message into [roomId] (MX-013). `Timeline
	 * .createMessageContent` is a synchronous call that builds a
	 * `RoomMessageEventContentWithoutRelation` from `MessageType.Text(TextMessageContent(body,
	 * formatted))`; the suspend `Timeline.send(content)` then fires it, returning an owned
	 * `SendHandle` bridged the same way [getRecentMessages] bridges `Room.timeline()`. Returns
	 * false, never throwing, when no session is retained, [roomId] cannot be found, or any step
	 * fails.
	 */
	@Synchronized
	override fun sendTextMessage(roomId: String, text: String): Boolean = sendText(roomId, text, null)

	/**
	 * Sends [text] as a reply to [inReplyToEventId] (MX-057) through the pinned AAR's suspend
	 * `Timeline.sendReply(RoomMessageEventContentWithoutRelation, String)`, which returns `Unit`
	 * and lets the SDK add the `m.relates_to.m.in_reply_to` relation (and forward any thread
	 * relation of the replied-to event). The message content is built exactly like
	 * [sendTextMessage]; a blank [inReplyToEventId] fails closed rather than sending ordinary text.
	 */
	@Synchronized
	override fun sendReplyMessage(roomId: String, inReplyToEventId: String, text: String): Boolean =
		inReplyToEventId.isNotBlank() && sendText(roomId, text, inReplyToEventId)

	/** MX-466: like [sendTextMessage] or [sendReplyMessage], with `MessageType.Emote` content. */
	@Synchronized
	override fun sendEmoteMessage(roomId: String, inReplyToEventId: String?, text: String): Boolean =
		inReplyToEventId?.isBlank() != true &&
			sendText(roomId, text, inReplyToEventId, emote = true)

	private fun sendText(
		roomId: String,
		text: String,
		inReplyToEventId: String?,
		emote: Boolean = false,
	): Boolean {
		val client = loginClient ?: return false
		var room: Any? = null
		var timeline: Any? = null
		var content: Any? = null
		var sendHandle: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
				?: throw SnapshotAdapterFailure()
			val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
			if (membership?.name != "JOINED") {
				return false
			}
			val loadedTimeline =
				invokeCloseableValue(room, "timeline", emptyArray(), emptyArray(), ::closeQuietly)
			timeline = loadedTimeline
			val createdContent = createTextContent(loadedTimeline, text, emote)
			content = createdContent
			val contentClass = Class.forName(ROOM_MESSAGE_EVENT_CONTENT_CLASS_NAME)
			if (inReplyToEventId == null) {
				sendHandle = invokeCloseableValue(
					loadedTimeline,
					"send",
					arrayOf(contentClass),
					arrayOf(createdContent),
					::closeQuietly,
				)
			} else {
				invokeUnit(
					loadedTimeline,
					"sendReply",
					arrayOf(contentClass, String::class.java),
					arrayOf(createdContent, inReplyToEventId),
				)
			}
			true
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			false
		} catch (e: Exception) {
			if (isUnauthorized(e)) handleSessionExpired()
			false
		} catch (e: LinkageError) {
			false
		} finally {
			closeQuietly(sendHandle)
			closeQuietly(content)
			closeQuietly(timeline)
			closeQuietly(room)
		}
	}

	private fun createTextContent(timeline: Any, text: String, emote: Boolean = false): Any {
		val formattedBodyClass = Class.forName(FORMATTED_BODY_CLASS_NAME)
		val contentName =
			if (emote) EMOTE_MESSAGE_CONTENT_CLASS_NAME else TEXT_MESSAGE_CONTENT_CLASS_NAME
		val typeName = if (emote) MESSAGE_TYPE_EMOTE_CLASS_NAME else MESSAGE_TYPE_TEXT_CLASS_NAME
		val textContent = Class.forName(contentName)
			.getConstructor(String::class.java, formattedBodyClass)
			.newInstance(text, null)
		val messageType = Class.forName(typeName)
			.getConstructor(textContent.javaClass)
			.newInstance(textContent)
		return timeline.javaClass
			.getMethod("createMessageContent", Class.forName(MESSAGE_TYPE_CLASS_NAME))
			.invoke(timeline, messageType)
			?: throw SnapshotAdapterFailure()
	}

	/**
	 * MX-058: suspend `Timeline.edit(EventOrTransactionId, EditedContent.RoomMessage)` (26.08.05),
	 * only after `getEventTimelineItemByEventId` shows an own, editable `MessageType.Text` event;
	 * foreign, media, redacted or unknown events and SDK failures return false, never throwing.
	 */
	@Synchronized
	override fun editTextMessage(roomId: String, eventId: String, text: String): Boolean {
		val client = loginClient ?: return false
		var room: Any? = null
		var timeline: Any? = null
		var item: Any? = null
		var content: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
				?: throw SnapshotAdapterFailure()
			val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
			if (membership?.name != "JOINED") {
				return false
			}
			val loadedTimeline =
				invokeCloseableValue(room, "timeline", emptyArray(), emptyArray(), ::closeQuietly)
			timeline = loadedTimeline
			val loadedItem = invokeCloseableValue(
				loadedTimeline,
				"getEventTimelineItemByEventId",
				arrayOf(String::class.java),
				arrayOf(eventId),
				::destroyQuietly,
			)
			item = loadedItem
			if (!isOwnEditableText(loadedItem)) return false
			val createdContent = createTextContent(loadedTimeline, text)
			content = createdContent
			val editedContent = Class.forName(EDITED_CONTENT_ROOM_MESSAGE_CLASS_NAME)
				.getConstructor(Class.forName(ROOM_MESSAGE_EVENT_CONTENT_CLASS_NAME))
				.newInstance(createdContent)
			val eventIdObj = Class.forName(EVENT_ID_CLASS_NAME)
				.getConstructor(String::class.java)
				.newInstance(eventId)
			invokeUnit(
				loadedTimeline,
				"edit",
				arrayOf(
					Class.forName(EVENT_OR_TRANSACTION_ID_CLASS_NAME),
					Class.forName(EDITED_CONTENT_CLASS_NAME),
				),
				arrayOf(eventIdObj, editedContent),
			)
			true
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			false
		} catch (e: Exception) {
			if (isUnauthorized(e)) handleSessionExpired()
			false
		} catch (e: LinkageError) {
			false
		} finally {
			closeQuietly(content)
			destroyQuietly(item)
			closeQuietly(timeline)
			closeQuietly(room)
		}
	}

	private fun isOwnEditableText(event: Any): Boolean {
		val eventClass = event.javaClass
		if (eventClass.getMethod("isOwn").invoke(event) != true) return false
		if (eventClass.getMethod("isEditable").invoke(event) != true) return false
		val content = eventClass.getMethod("getContent").invoke(event)
		if (content?.javaClass?.simpleName != "MsgLike") return false
		val msgLike = content.javaClass.getMethod("getContent").invoke(content)
		val kind = msgLike.javaClass.getMethod("getKind").invoke(msgLike)
		if (kind.javaClass.simpleName != "Message") return false
		val message = kind.javaClass.getMethod("getContent").invoke(kind)
		val messageType = message.javaClass.getMethod("getMsgType").invoke(message)
		return Class.forName(MESSAGE_TYPE_TEXT_CLASS_NAME).isInstance(messageType)
	}

	@Synchronized
	override fun prepareFileMessage(roomId: String): ConnectorFileSender.PreparedFileSend? {
		val capturedClient = loginClient ?: return null
		return ConnectorFileSender.PreparedFileSend { bytes, name, mime ->
			synchronized(this) {
				loginClient === capturedClient &&
					sendAttachment(roomId, bytes, name, mime, false)
			}
		}
	}

	/**
	 * Marks [roomId] read via the pinned AAR's suspend `Room.markAsRead(ReceiptType)` (MX-019),
	 * bridged the same way [invokeUnit] bridges `login`/`logout`. Sends `ReceiptType.READ_PRIVATE`
	 * (a private read receipt) to prevent metadata leak. Returns false, never throwing, when
	 * no session is retained, [roomId] cannot be found, or the SDK call fails.
	 */
	@Synchronized
	override fun markRead(roomId: String): Boolean = updateReadState(roomId, false)

	override fun prepareMarkAllRead(): PreparedMarkAllRead? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		val isCurrent = { synchronized(lifecycleLock) { activeGeneration === generation } }
		return PreparedMarkAllRead { onRead ->
			val rooms = synchronized(this) { if (isCurrent()) joinedReadStates() else null }
			var complete = rooms != null
			// Locked per room, so a long run does not stall sign-out or other room work.
			rooms?.forEach { (roomId, unread) ->
				val read = synchronized(this) {
					isCurrent() && (!unread || updateReadState(roomId, false)) && isCurrent()
				}
				if (read) onRead(roomId) else complete = false
			}
			complete
		}
	}

	/**
	 * Every joined room's id, paired with whether it may still be unread (an unknown state counts).
	 * Null if the rooms cannot be listed, which must not pass for having none.
	 */
	private fun joinedReadStates(): List<Pair<String, Boolean>>? {
		val client = loginClient ?: return null
		var rooms = emptyList<Any>()
		return try {
			@Suppress("UNCHECKED_CAST")
			rooms = client.javaClass.getMethod("rooms").invoke(client) as List<Any>
			rooms.filter { room ->
				val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
				membership?.name == "JOINED" &&
					!(room.javaClass.getMethod("isSpace").invoke(room) as Boolean)
			}.map { room ->
				val info = readJoinedInfo(room)
				val id = room.javaClass.getMethod("id").invoke(room) as String
				id to (info.unreadCount != 0 || info.isMarkedUnread != false)
			}
		} catch (e: Exception) {
			if (isUnauthorized(e)) handleSessionExpired()
			null
		} catch (e: LinkageError) {
			null
		} finally {
			rooms.forEach(::closeQuietly)
		}
	}

	override fun prepareMarkUnread(roomId: String): PreparedMarkUnread? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : PreparedMarkUnread {
			override fun isCurrent(): Boolean = synchronized(lifecycleLock) {
				activeGeneration === generation
			}
			override fun markUnread(): Boolean =
				synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
					isCurrent() && updateReadState(roomId, true) && isCurrent()
				}
		}
	}

	override fun prepareFavourite(roomId: String): ((Boolean) -> Boolean)? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		val isCurrent = { synchronized(lifecycleLock) { activeGeneration === generation } }
		return { favourite ->
			synchronized(this) {
				isCurrent() &&
					writeJoinedRoom(roomId) { room ->
						// suspend Room.setIsFavourite(isFavourite: Boolean, tagOrder: Double?) (26.08.05)
						val types =
							arrayOf<Class<*>>(Boolean::class.javaPrimitiveType!!, Double::class.javaObjectType)
						invokeUnit(room, "setIsFavourite", types, arrayOf(favourite, null))
					} &&
					isCurrent()
			}
		}
	}

	override fun prepareDisplayNameChange(name: String): (() -> Boolean)? {
		val value = MatrixAuthSession.normalizeDisplayName(name) ?: return null
		// suspend Client.setDisplayName(name: String) (26.08.05)
		return prepareAccountWrite { client ->
			invokeUnit(client, "setDisplayName", arrayOf(String::class.java), arrayOf(value))
		}
	}

	override fun prepareKeyRecovery(recoveryKey: String): (() -> Boolean)? {
		val key = recoveryKey.trim().takeIf { it.isNotEmpty() } ?: return null
		// suspend Encryption.recover(recoveryKey: String) (26.08.05)
		return prepareAccountWrite { client ->
			val encryption = client.javaClass.getMethod("encryption").invoke(client)!!
			try {
				invokeUnit(encryption, "recover", arrayOf(String::class.java), arrayOf(key))
			} finally {
				closeQuietly(encryption)
			}
		}
	}

	/** True only if [write] succeeded on the client that was signed in when this was prepared. */
	private fun prepareAccountWrite(write: (Any) -> Unit): (() -> Boolean)? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }
		return {
			try {
				val client = synchronized(this) { loginClient?.takeIf { isCurrent() } }
				client?.let(write)
				client != null && isCurrent()
			} catch (e: Exception) {
				// The error text may echo the input, so it is never read as expiry evidence.
				val target = (e as? InvocationTargetException)?.targetException ?: e
				if (e is InterruptedException) {
					Thread.currentThread().interrupt()
				} else if (isCurrent() && hasExpiredTokenType(target)) {
					handleSessionExpired()
				}
				false
			} catch (_: LinkageError) {
				false
			}
		}
	}

	override fun prepareDirectorySearch(): ConnectorRoomDirectory.PreparedSearch? {
		// Called on the main thread: the client monitor, held across network calls, waits.
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		val monitor: Any = this
		return object : ConnectorRoomDirectory.PreparedSearch {
			override fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }

			// The monitor only guards reading the client; a slow directory must not hold it.
			override fun search(query: String, limit: Int) =
				synchronized(monitor) { loginClient.takeIf { isCurrent() } }
					?.let { searchDirectory(it, query, limit, ::isCurrent) }?.takeIf { isCurrent() }
		}
	}

	private fun searchDirectory(
		client: Any,
		query: String,
		limit: Int,
		isCurrent: () -> Boolean,
	): List<ConnectorRoomDirectory.Entry>? {
		var search: Any? = null
		var task: Any? = null
		return try {
			val directory = client.javaClass.getMethod("roomDirectorySearch").invoke(client)
			search = directory
			// search(filter, batchSize: UInt, viaServerName) fetches the first page only.
			invokeValue(
				checkNotNull(directory),
				"search-Yuhug_o",
				arrayOf(String::class.java, Int::class.javaPrimitiveType!!, String::class.java),
				arrayOf(query, limit, null),
			)
			// The listener is first called with a reset to everything loaded, even if nothing.
			val loaded = AtomicReference<List<Any?>>()
			val delivered = CountDownLatch(1)
			val listenerClass = Class.forName(DIRECTORY_LISTENER_CLASS_NAME)
			val listener = createTimelineListener(listenerClass) { updates ->
				val first = (updates as? List<*>)?.firstOrNull() ?: return@createTimelineListener
				val values = first.javaClass.getMethod("getValues").invoke(first) as List<*>
				if (loaded.compareAndSet(null, values)) delivered.countDown()
			}
			task = invokeCloseableValue(
				directory,
				"results",
				arrayOf(listenerClass),
				arrayOf(listener),
				::cancelAndCloseQuietly,
			)
			if (!delivered.await(discoveryTimeoutMs, TimeUnit.MILLISECONDS)) return null
			loaded.get().take(limit).mapNotNull { it?.let(::directoryEntry) }
		} catch (_: InterruptedException) {
			Thread.currentThread().interrupt()
			null
		} catch (e: Exception) {
			if (isCurrent() && isUnauthorized(e)) handleSessionExpired()
			null
		} catch (_: LinkageError) {
			null
		} finally {
			cancelAndCloseQuietly(task)
			closeQuietly(search)
		}
	}

	/** Null for rooms that joining directly cannot enter. */
	private fun directoryEntry(room: Any): ConnectorRoomDirectory.Entry? {
		fun read(getter: String) = room.javaClass.getMethod(getter).invoke(room)
		val joinRule = (read("getJoinRule") as? Enum<*>)?.name
		if (joinRule == "KNOCK" || joinRule == "INVITE") return null
		return ConnectorRoomDirectory.Entry(
			roomId = read("getRoomId") as String,
			alias = read("getAlias") as? String,
			name = read("getName") as? String,
			topic = read("getTopic") as? String,
			memberCount = read("getJoinedMembers-s-VKNKU") as Long,
		)
	}

	override fun prepareJoinRoom(identifier: String): (() -> Boolean)? {
		val value = identifier.trim()
		if (!value.matches(Regex("[!#][^\\s:]+:[^\\s]+"))) return null
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		var joined = false
		return {
			synchronized(this) {
				fun current() = synchronized(lifecycleLock) { activeGeneration === generation }
				if (!current()) return@synchronized false
				if (joined) return@synchronized true
				try {
					val client = loginClient ?: return@synchronized false
					val room = invokeCloseableValue(
						client,
						"joinRoomByIdOrAlias",
						arrayOf(String::class.java, List::class.java),
						arrayOf(value, emptyList<String>()),
						::closeQuietly,
					)
					closeQuietly(room)
					joined = current()
					joined
				} catch (_: InterruptedException) {
					Thread.currentThread().interrupt()
					false
				} catch (e: Exception) {
					if (isUnauthorized(e)) handleSessionExpired()
					false
				} catch (_: LinkageError) {
					false
				}
			}
		}
	}

	private class DirectChatAttempt {
		val latch = CountDownLatch(1)
		val outcome = AtomicReference<Result<String>>()
	}

	private val directChatAttempts = mutableMapOf<Pair<Any, String>, DirectChatAttempt>()

	/**
	 * Prepares a direct chat with [userId].
	 *
	 * Note: Direct chat creation triggers the Matrix Rust SDK's createRoom with
	 * [RoomPreset.TRUSTED_PRIVATE_CHAT], isDirect=true, and [RoomVisibility.Private].
	 * If the SDK call times out after [discoveryTimeoutMs], the background creation
	 * may still complete on the server. To prevent duplicate room creations on retry,
	 * in-flight attempts for the same active session generation and target user ID
	 * are retained: subsequent retries await the in-flight operation and reuse any
	 * successfully created room instead of dispatching another createRoom call.
	 * Once consumed by the caller, or if the call fails with an error, the attempt is
	 * evicted from the pending attempts map so subsequent fresh chats or retries are
	 * not bound to stale completed rooms.
	 */
	override fun prepareDirectChat(userId: String): PreparedDirectChat? {
		val value = userId.trim()
		if (!value.matches(Regex("@[^\\s:]+:[^\\s]+"))) return null
		return prepareRoomCreation(value) { client, attempt ->
			createRoomReflective(client, attempt, null, value)
		}
	}

	override fun prepareCreateGroup(name: String): PreparedDirectChat? {
		val value = name.trim()
		if (value.isEmpty() || value.length > 100) return null
		val prepared = prepareRoomCreation("\n$value") { client, attempt ->
			createRoomReflective(client, attempt, value, null)
		} ?: return null
		return object : PreparedDirectChat by prepared {
			override fun start(): String? =
				prepared.start()?.takeIf { isEncryptionConfirmed(it) && prepared.isCurrent() }
		}
	}

	private fun isEncryptionConfirmed(roomId: String): Boolean {
		val client = synchronized(this) { loginClient } ?: return false
		var room: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
			val state = room?.let {
				invokeCloseableValue(it, "latestEncryptionState", emptyArray(), emptyArray(), {})
			}
			(state as? Enum<*>)?.name == "ENCRYPTED"
		} catch (_: Exception) {
			false
		} finally {
			closeQuietly(room)
		}
	}

	private fun prepareRoomCreation(
		value: String,
		create: (Any, DirectChatAttempt) -> Unit,
	): PreparedDirectChat? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		var createdRoomId: String? = null
		return object : PreparedDirectChat {
			override fun isCurrent(): Boolean =
				synchronized(lifecycleLock) { activeGeneration === generation }

			override fun start(): String? {
				val key = Pair(generation, value)
				val (attempt, isNew) = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
					if (!isCurrent()) return null
					if (createdRoomId != null) return createdRoomId
					if (loginClient == null) return null
					val existing = directChatAttempts[key]
					if (existing != null) {
						val completedOutcome = existing.outcome.get()
						if (completedOutcome != null) {
							val completedRoom = completedOutcome.getOrNull()
							if (completedRoom != null) {
								directChatAttempts.remove(key)
								createdRoomId = completedRoom
								return completedRoom
							}
							val newAttempt = DirectChatAttempt()
							directChatAttempts[key] = newAttempt
							Pair(newAttempt, true)
						} else {
							Pair(existing, false)
						}
					} else {
						val newAttempt = DirectChatAttempt()
						directChatAttempts[key] = newAttempt
						Pair(newAttempt, true)
					}
				}

				if (isNew) {
					try {
						val client = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
							if (!isCurrent()) return null
							loginClient
						} ?: return null
						create(client, attempt)
					} catch (e: Exception) {
						val cause = (e as? InvocationTargetException)?.targetException ?: e
						attempt.outcome.set(Result.failure(cause))
						attempt.latch.countDown()
					}
				}

				val completedInTime = try {
					attempt.latch.await(discoveryTimeoutMs, TimeUnit.MILLISECONDS)
				} catch (e: InterruptedException) {
					Thread.currentThread().interrupt()
					return null
				}

				if (!completedInTime) {
					return null
				}

				val result = attempt.outcome.get() ?: return null
				return result.fold(
					onSuccess = { roomId ->
						synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
							directChatAttempts.remove(key)
						}
						if (isCurrent()) {
							createdRoomId = roomId
							roomId
						} else {
							null
						}
					},
					onFailure = { error ->
						synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
							directChatAttempts.remove(key)
						}
						if (error is Exception && isUnauthorized(error)) {
							handleSessionExpired()
						}
						null
					},
				)
			}
		}
	}

	private fun createRoomReflective(
		client: Any,
		attempt: DirectChatAttempt,
		name: String?,
		userId: String?,
	) {
		val createRoomParamsClass = Class.forName(CREATE_ROOM_PARAMETERS_CLASS_NAME)
		val privateVisibility = try {
			val privateClass = Class.forName(ROOM_VISIBILITY_PRIVATE_CLASS_NAME)
			try {
				privateClass.getField("INSTANCE").get(null)
			} catch (_: NoSuchFieldException) {
				privateClass.getConstructor().newInstance()
			}
		} catch (_: Exception) {
			null
		}
		val presetClass = Class.forName(ROOM_PRESET_CLASS_NAME)
		val preset = presetClass.getMethod("valueOf", String::class.java)
			.invoke(null, if (userId != null) "TRUSTED_PRIVATE_CHAT" else "PRIVATE_CHAT")
		val constructor = createRoomParamsClass.constructors.first { it.parameterTypes.size == 13 }
		val params = constructor.newInstance(
			name,
			null, // topic
			true, // isEncrypted
			userId != null, // isDirect
			privateVisibility,
			preset,
			userId?.let(::listOf), // invite
			null, // avatar
			null, // powerLevelContentOverride
			null, // joinRuleOverride
			null, // historyVisibilityOverride
			null, // canonicalAlias
			false, // isSpace
		)
		val method = client.javaClass.getMethod(
			"createRoom",
			createRoomParamsClass,
			Continuation::class.java,
		)
		val continuation = object : Continuation<Any?> {
			override val context: CoroutineContext = EmptyCoroutineContext
			override fun resumeWith(res: Result<Any?>) {
				val mapped = res.mapCatching { r ->
					(r as? String) ?: throw SnapshotAdapterFailure()
				}
				attempt.outcome.set(mapped)
				attempt.latch.countDown()
			}
		}
		val invokeResult = method.invoke(client, params, continuation)
		if (invokeResult !== COROUTINE_SUSPENDED) {
			val roomId = invokeResult as? String
			if (roomId != null) {
				attempt.outcome.set(Result.success(roomId))
			} else {
				attempt.outcome.set(Result.failure(SnapshotAdapterFailure()))
			}
			attempt.latch.countDown()
		}
	}

	override fun getDeviceTrustState(): MatrixDeviceTrustState = synchronized(this) {
		val client = loginClient ?: return MatrixDeviceTrustState.UNVERIFIED
		try {
			val encMethod = client.javaClass.methods.firstOrNull { it.name == "encryption" }
				?: return MatrixDeviceTrustState.UNVERIFIED
			val encryption = encMethod.invoke(client) ?: return MatrixDeviceTrustState.UNVERIFIED
			val stateMethod = encryption.javaClass.methods.firstOrNull { it.name == "verificationState" }
				?: return MatrixDeviceTrustState.UNVERIFIED
			val state = stateMethod.invoke(encryption)
			if (state?.toString() == "VERIFIED") {
				MatrixDeviceTrustState.VERIFIED
			} else {
				MatrixDeviceTrustState.UNVERIFIED
			}
		} catch (_: Exception) {
			MatrixDeviceTrustState.UNVERIFIED
		}
	}

	override fun startVerification(
		listener: (MatrixVerificationState) -> Unit,
		timeoutMs: Long,
	): MatrixVerificationSessionHandle? = synchronized(this) {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		val client = loginClient ?: return null
		val ownUserId = currentUserId() ?: try {
			client.javaClass.getMethod("userId").invoke(client) as? String
		} catch (_: Exception) {
			null
		}
		fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }
		val controller = try {
			invokeCloseableValue(
				client,
				"getSessionVerificationController",
				emptyArray(),
				emptyArray(),
				::closeQuietly,
			)
		} catch (_: Exception) {
			return null
		}

		val delegateClass = try {
			Class.forName(
				"org.matrix.rustcomponents.sdk.SessionVerificationControllerDelegate",
				true,
				client.javaClass.classLoader,
			)
		} catch (_: Exception) {
			closeQuietly(controller)
			return null
		}

		val scheduledFutureRef = AtomicReference<ScheduledFuture<*>?>()
		val closed = AtomicBoolean(false)
		val syncThreadRef = AtomicReference<Thread?>()
		val handleRef = AtomicReference<MatrixVerificationSessionHandle?>()

		val syncService = try {
			val syncServiceMethod = client.javaClass.methods.firstOrNull {
				it.name == "syncService" && it.parameterTypes.isEmpty()
			}
			if (syncServiceMethod != null) {
				val builder = syncServiceMethod.invoke(client)
				invokeCloseableValue(builder, "finish", emptyArray(), emptyArray(), ::closeQuietly)
			} else {
				null
			}
		} catch (_: Exception) {
			null
		}

		fun execute(onRejected: () -> Unit, task: Runnable) {
			try {
				typingExecutor.execute(task)
			} catch (_: RuntimeException) {
				onRejected()
			}
		}

		fun closeResources() {
			if (syncService != null) {
				try {
					invokeUnit(syncService, "stop", emptyArray(), emptyArray())
				} catch (_: Exception) {}
				closeQuietly(syncService)
			}
			closeQuietly(controller)
		}

		fun finishSession(terminalState: MatrixVerificationState, action: String? = null) {
			if (!closed.compareAndSet(false, true)) return
			scheduledFutureRef.getAndSet(null)?.cancel(false)
			syncThreadRef.getAndSet(null)?.interrupt()
			synchronized(lifecycleLock) {
				activeVerificationSessions.remove(handleRef.get())
			}
			execute(::closeResources) {
				if (action != null) {
					try {
						invokeUnit(controller, action, emptyArray(), emptyArray())
					} catch (_: Exception) {}
				}
				closeResources()
			}
			if (isCurrent()) listener(terminalState)
		}

		fun failSession() = finishSession(MatrixVerificationState.Failed)

		if (syncService != null) {
			execute(::failSession) {
				if (closed.get() || !isCurrent()) return@execute
				try {
					invokeUnit(syncService, "start", emptyArray(), emptyArray())
				} catch (_: Exception) {}
			}
			if (closed.get()) return null
		} else {
			val syncOnceMethod = client.javaClass.methods.firstOrNull { it.name == "syncOnceV2" }
			if (syncOnceMethod != null) {
				val syncSettingsClass = try {
					Class.forName(
						"org.matrix.rustcomponents.sdk.SyncSettingsV2",
						true,
						client.javaClass.classLoader,
					)
				} catch (_: Exception) {
					null
				}
				val syncSettings = syncSettingsClass?.let { clazz ->
					try {
						clazz.constructors.firstOrNull { it.parameterCount == 4 }
							?.newInstance(null, false, 3, null)
					} catch (_: Exception) {
						null
					}
				}
				val thread = Thread({
					while (!closed.get() && isCurrent()) {
						try {
							if (syncSettings != null) {
								invokeUnit(
									client,
									"syncOnceV2",
									arrayOf(syncSettingsClass),
									arrayOf(syncSettings),
								)
							} else {
								invokeUnit(client, "syncOnceV2", emptyArray(), emptyArray())
							}
						} catch (_: Exception) {
							if (closed.get() || !isCurrent()) break
							try {
								Thread.sleep(1000)
							} catch (_: InterruptedException) {
								break
							}
						}
					}
				}, "matrix-verification-sync").apply {
					isDaemon = true
					start()
				}
				syncThreadRef.set(thread)
			}
		}

		val hasNonEmptyData = AtomicBoolean(false)

		val delegateProxy = Proxy.newProxyInstance(
			delegateClass.classLoader,
			arrayOf(delegateClass),
		) { _, method, args ->
			when (method.name) {
				"didReceiveVerificationRequest" -> {
					val details = args?.getOrNull(0)
					val flowId = details?.let { d ->
						try {
							d.javaClass.getMethod("getFlowId").invoke(d) as? String
						} catch (_: Exception) {
							null
						}
					}
					val senderId = details?.let { d ->
						try {
							val profile = d.javaClass.getMethod("getSenderProfile").invoke(d)
							profile?.javaClass?.getMethod("getUserId")?.invoke(profile) as? String
						} catch (_: Exception) {
							null
						} ?: run {
							try {
								d.javaClass.getMethod("getUserId").invoke(d) as? String
							} catch (_: Exception) {
								null
							}
						} ?: run {
							try {
								d.javaClass.getMethod("getSenderId").invoke(d) as? String
							} catch (_: Exception) {
								null
							}
						}
					}
					execute(::failSession) {
						if (closed.get() || !isCurrent()) return@execute
						if (ownUserId.isNullOrBlank() ||
							senderId.isNullOrBlank() ||
							senderId.trim() != ownUserId.trim()
						) {
							return@execute
						}
						try {
							if (flowId != null) {
								try {
									invokeUnit(
										controller,
										"acknowledgeVerificationRequest",
										arrayOf(String::class.java, String::class.java),
										arrayOf(senderId, flowId),
									)
								} catch (_: Exception) {}
							}
							if (closed.get() || !isCurrent()) return@execute
							invokeUnit(controller, "acceptVerificationRequest", emptyArray(), emptyArray())
						} catch (_: Exception) {}
					}
					null
				}
				"didAcceptVerificationRequest" -> {
					execute(::failSession) {
						if (closed.get() || !isCurrent()) return@execute
						try {
							invokeUnit(controller, "startSasVerification", emptyArray(), emptyArray())
						} catch (_: Exception) {}
					}
					null
				}
				"didStartSasVerification" -> {
					if (!closed.get() && isCurrent()) listener(MatrixVerificationState.AwaitingPeer)
					null
				}
				"didReceiveVerificationData" -> {
					if (!closed.get() && isCurrent()) {
						val data = args?.getOrNull(0)
						val emojis = extractVerificationEmojis(data)
						if (emojis.isEmpty()) {
							finishSession(MatrixVerificationState.Failed, "cancelVerification")
						} else {
							hasNonEmptyData.set(true)
							listener(MatrixVerificationState.Comparing(emojis))
						}
					}
					null
				}
				"didFinish" -> {
					if (isCurrent()) finishSession(MatrixVerificationState.Verified)
					null
				}
				"didCancel" -> {
					if (isCurrent()) finishSession(MatrixVerificationState.Cancelled)
					null
				}
				"didFail" -> {
					if (isCurrent()) finishSession(MatrixVerificationState.Failed)
					null
				}
				"hashCode" -> System.identityHashCode(controller)
				"equals" -> false
				"toString" -> "SessionVerificationControllerDelegateProxy"
				else -> null
			}
		}

		try {
			controller.javaClass.getMethod("setDelegate", delegateClass).invoke(controller, delegateProxy)
			if (!closed.get() && isCurrent()) listener(MatrixVerificationState.Requesting)
			execute(::failSession) {
				if (closed.get() || !isCurrent()) return@execute
				try {
					invokeUnit(controller, "requestDeviceVerification", emptyArray(), emptyArray())
				} catch (_: Exception) {
					finishSession(MatrixVerificationState.Failed)
				}
			}
		} catch (e: Exception) {
			finishSession(MatrixVerificationState.Failed)
			return null
		}

		if (closed.get()) return null
		val timeoutTask = try {
			verificationTimerExecutor.schedule({
				finishSession(MatrixVerificationState.TimedOut, "cancelVerification")
			}, timeoutMs, TimeUnit.MILLISECONDS)
		} catch (_: RuntimeException) {
			failSession()
			return null
		}
		scheduledFutureRef.set(timeoutTask)
		if (closed.get()) timeoutTask.cancel(false)

		val confirmed = AtomicBoolean(false)

		val handle = object : MatrixVerificationSessionHandle {
			override fun confirm() {
				if (!hasNonEmptyData.get()) return
				if (closed.get() || !isCurrent() || !confirmed.compareAndSet(false, true)) return
				execute(::failSession) {
					if (closed.get() || !isCurrent()) return@execute
					try {
						invokeUnit(controller, "approveVerification", emptyArray(), emptyArray())
					} catch (_: Exception) {
						finishSession(MatrixVerificationState.Failed)
					}
				}
			}

			override fun decline() {
				finishSession(MatrixVerificationState.Failed, "declineVerification")
			}

			override fun cancel() {
				finishSession(MatrixVerificationState.Cancelled, "cancelVerification")
			}
		}
		val current = synchronized(lifecycleLock) {
			if (activeGeneration === generation && !closed.get()) {
				handleRef.set(handle)
				activeVerificationSessions.add(handle)
				true
			} else {
				false
			}
		}
		if (!current) {
			handle.cancel()
			return null
		}

		return handle
	}

	private fun extractVerificationEmojis(data: Any?): List<MatrixVerificationEmoji> {
		if (data == null) return emptyList()
		try {
			val getEmojisMethod = data.javaClass.methods.firstOrNull { it.name == "getEmojis" }
			if (getEmojisMethod != null) {
				val list = getEmojisMethod.invoke(data) as? List<*> ?: return emptyList()
				return list.mapNotNull { item ->
					if (item == null) return@mapNotNull null
					val symbol = item.javaClass.getMethod("symbol").invoke(item) as? String ?: ""
					val desc = item.javaClass.getMethod("description").invoke(item) as? String ?: ""
					MatrixVerificationEmoji(symbol, desc)
				}
			}
			val getValuesMethod = data.javaClass.methods.firstOrNull { it.name == "getValues" }
			if (getValuesMethod != null) {
				val list = getValuesMethod.invoke(data) as? List<*> ?: return emptyList()
				return list.mapNotNull { item ->
					item?.let { MatrixVerificationEmoji(it.toString(), "") }
				}
			}
		} catch (_: Exception) {}
		return emptyList()
	}

	override fun prepareAcceptInvitation(roomId: String): PreparedAccept? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : PreparedAccept {
			private var accepted = false
			override fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }
			override fun accept(): Boolean = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
				if (!isCurrent()) return@synchronized false
				if (accepted) return@synchronized true
				var room: Any? = null
				try {
					val client = loginClient ?: return@synchronized false
					room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
						?: return@synchronized false
					val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
					if (membership?.name == "JOINED") return@synchronized true
					if (membership?.name != "INVITED") return@synchronized false
					invokeUnit(room, "join", emptyArray(), emptyArray())
					accepted = isCurrent()
					accepted
				} catch (e: InterruptedException) {
					Thread.currentThread().interrupt()
					false
				} catch (e: Exception) {
					if (isUnauthorized(e)) handleSessionExpired()
					false
				} catch (e: LinkageError) {
					false
				} finally {
					closeQuietly(room)
				}
			}
		}
	}

	override fun prepareDeclineInvitation(roomId: String): PreparedDecline? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : PreparedDecline {
			private var declined = false
			override fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }
			override fun decline(): Boolean = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
				if (!isCurrent()) return@synchronized false
				if (declined) return@synchronized true
				var room: Any? = null
				try {
					val client = loginClient ?: return@synchronized false
					room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
						?: return@synchronized false
					val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
					if (membership?.name == "LEFT") return@synchronized true
					if (membership?.name != "INVITED") return@synchronized false
					invokeUnit(room, "leave", emptyArray(), emptyArray())
					declined = isCurrent()
					declined
				} catch (e: InterruptedException) {
					Thread.currentThread().interrupt()
					false
				} catch (e: Exception) {
					if (isUnauthorized(e)) handleSessionExpired()
					false
				} catch (e: LinkageError) {
					false
				} finally {
					closeQuietly(room)
				}
			}
		}
	}

	override fun prepareLeave(roomId: String): PreparedLeave? {
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		return object : PreparedLeave {
			override fun isCurrent() = synchronized(lifecycleLock) { activeGeneration === generation }
			override fun leave(): Boolean = synchronized(this@ReflectiveMatrixHomeserverDiscoveryClient) {
				if (!isCurrent()) return@synchronized false
				var room: Any? = null
				try {
					val client = loginClient ?: return@synchronized false
					room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
						?: return@synchronized false
					invokeUnit(room, "leave", emptyArray(), emptyArray())
					directChatAttempts.entries.removeIf { it.value.outcome.get()?.getOrNull() == roomId }
					isCurrent()
				} catch (e: InterruptedException) {
					Thread.currentThread().interrupt()
					false
				} catch (e: Exception) {
					if (isUnauthorized(e)) handleSessionExpired()
					false
				} catch (e: LinkageError) {
					false
				} finally {
					closeQuietly(room)
				}
			}
		}
	}

	private fun updateReadState(roomId: String, unread: Boolean) = writeJoinedRoom(roomId) { room ->
		if (!unread) {
			val receiptTypeClass = Class.forName(RECEIPT_TYPE_CLASS_NAME)
			val readReceiptType = receiptTypeClass.getField("READ_PRIVATE").get(null)
			invokeUnit(room, "markAsRead", arrayOf(receiptTypeClass), arrayOf(readReceiptType))
		}
		// SDK 26.08.05 explicitly leaves the flag unchanged in markAsRead.
		invokeUnit(room, "setUnreadFlag", arrayOf(Boolean::class.javaPrimitiveType!!), arrayOf(unread))
	}

	private fun writeJoinedRoom(roomId: String, write: (Any) -> Unit): Boolean {
		val client = loginClient ?: return false
		var room: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
				?: throw SnapshotAdapterFailure()
			val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
			if (membership?.name != "JOINED") {
				return false
			}
			write(room)
			true
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			false
		} catch (e: Exception) {
			if (isUnauthorized(e)) handleSessionExpired()
			false
		} catch (e: LinkageError) {
			false
		} finally {
			closeQuietly(room)
		}
	}

	@Synchronized
	override fun deleteMessage(roomId: String, eventId: String): Boolean {
		val client = loginClient ?: return false
		var room: Any? = null
		var timeline: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
				?: throw SnapshotAdapterFailure()
			val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
			if (membership?.name != "JOINED") {
				return false
			}
			val loadedTimeline =
				invokeCloseableValue(room, "timeline", emptyArray(), emptyArray(), ::closeQuietly)
			timeline = loadedTimeline

			val eventIdClass = Class.forName(EVENT_ID_CLASS_NAME)
			val eventIdObj = eventIdClass.getConstructor(String::class.java).newInstance(eventId)

			invokeUnit(
				loadedTimeline,
				"redactEvent",
				arrayOf(
					Class.forName(EVENT_OR_TRANSACTION_ID_CLASS_NAME),
					String::class.java,
				),
				arrayOf(eventIdObj, null),
			)
			true
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			false
		} catch (e: Exception) {
			if (isUnauthorized(e)) handleSessionExpired()
			false
		} catch (e: LinkageError) {
			false
		} finally {
			closeQuietly(timeline)
			closeQuietly(room)
		}
	}

	// MX-485: not `Timeline.sendPollResponse`, which only logs a failed send. `Room.sendRaw`
	// (26.08.05) sends the MSC3381 response directly and throws on failure.
	@Synchronized
	override fun sendPollResponse(roomId: String, eventId: String, answerId: String): Boolean {
		val client = loginClient ?: return false
		var room: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
				?: return false
			val type = "org.matrix.msc3381.poll.response"
			val content = "{\"m.relates_to\":{\"rel_type\":\"m.reference\"," +
				"\"event_id\":${jsonString(eventId)}}," +
				"\"$type\":{\"answers\":[${jsonString(answerId)}]}}"
			val parameters = arrayOf<Class<*>>(String::class.java, String::class.java)
			invokeUnit(room, "sendRaw", parameters, arrayOf(type, content))
			true
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			false
		} catch (e: Exception) {
			if (isUnauthorized(e)) handleSessionExpired()
			false
		} catch (e: LinkageError) {
			false
		} finally {
			closeQuietly(room)
		}
	}

	private fun jsonString(value: String): String = value.map {
		if (it == '"' || it == '\\' || it < ' ') "\\u%04x".format(it.toInt()) else it.toString()
	}.joinToString("", "\"", "\"")

	/**
	 * MX-059: suspend `Timeline.toggleReaction(EventOrTransactionId, String)` (26.08.05);
	 * duplicate in-flight submissions for the same (room, event, reaction) are rejected so
	 * rapid taps do not double-toggle or race. Duplicate registration is recorded before
	 * acquiring the client monitor so overlapping calls reject immediately rather than
	 * serializing. On timeout or cancellation, duplicate protection is retained until the
	 * native operation completes or cancels. Unknown events and SDK failures return false,
	 * never throwing.
	 */
	override fun sendReaction(roomId: String, eventId: String, reaction: String): Boolean {
		if (reaction.isBlank() || eventId.isBlank()) return false
		val flightKey = "$roomId:$eventId:$reaction"
		if (!inFlightReactions.add(flightKey)) return false
		return toggleReactionInternal(roomId, eventId, reaction, flightKey) != null
	}

	/**
	 * MX-060: removes the user's own [reaction] on [eventId] in [roomId].
	 * Tracks SDK ownership to verify that the logged-in user actually added [reaction] to this
	 * event before invoking the SDK's suspend `Timeline.toggleReaction(EventOrTransactionId, String)`.
	 * Reuses the opened timeline to avoid closing and reopening before toggle. If the state changes
	 * between lookup and toggle so that toggle adds the reaction (returning true) instead of
	 * removing it (returning false), recovers by toggling again to remove the newly added reaction
	 * and returns false without claiming success. Recovery is owned by the completion path and
	 * retains operation ownership (inFlightReactions guard) across the initial toggle and recovery
	 * even if the waiting caller times out or is interrupted, ensuring late additions are cleaned up
	 * and the guard is never leaked.
	 * If the event cannot be found, the user does not own
	 * the reaction, or the SDK call fails, returns false -- never throwing.
	 */
	override fun removeReaction(roomId: String, eventId: String, reaction: String): Boolean {
		if (reaction.isBlank() || eventId.isBlank() || roomId.isBlank()) return false
		val flightKey = "$roomId:$eventId:$reaction"
		if (!inFlightReactions.add(flightKey)) return false

		val client = loginClient
		if (client == null) {
			inFlightReactions.remove(flightKey)
			return false
		}
		val currentUserId = try {
			client.javaClass.getMethod("userId").invoke(client) as? String
		} catch (e: Exception) {
			null
		}
		if (currentUserId.isNullOrBlank()) {
			inFlightReactions.remove(flightKey)
			return false
		}

		var room: Any? = null
		var timeline: Any? = null
		val ownsReaction = try {
			val loadedRoom =
				client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
					?: throw SnapshotAdapterFailure()
			room = loadedRoom
			val membership = loadedRoom.javaClass.getMethod("membership").invoke(loadedRoom) as? Enum<*>
			if (membership?.name != "JOINED") {
				closeQuietly(loadedRoom)
				inFlightReactions.remove(flightKey)
				return false
			}
			val loadedTimeline =
				invokeCloseableValue(loadedRoom, "timeline", emptyArray(), emptyArray(), ::closeQuietly)
			timeline = loadedTimeline
			val loadedItem = invokeCloseableValue(
				loadedTimeline,
				"getEventTimelineItemByEventId",
				arrayOf(String::class.java),
				arrayOf(eventId),
				::destroyQuietly,
			)
			try {
				hasOwnReaction(loadedItem, reaction, currentUserId)
			} finally {
				destroyQuietly(loadedItem)
			}
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			false
		} catch (e: Exception) {
			false
		} catch (e: LinkageError) {
			false
		}

		if (!ownsReaction) {
			closeQuietly(timeline)
			closeQuietly(room)
			inFlightReactions.remove(flightKey)
			return false
		}

		// Reuse the open room and timeline directly to avoid closing and reopening.
		val added = toggleReactionInternal(
			roomId,
			eventId,
			reaction,
			flightKey,
			room,
			timeline,
			recoverOnAdded = true,
		)
		return added == false
	}

	private fun hasOwnReaction(item: Any, reaction: String, currentUserId: String): Boolean {
		val eventClass = item.javaClass
		val content = eventClass.getMethod("getContent").invoke(item) ?: return false
		if (content.javaClass.simpleName != "MsgLike") return false
		val msgLike = content.javaClass.getMethod("getContent").invoke(content) ?: return false
		val reactions =
			msgLike.javaClass.getMethod("getReactions").invoke(msgLike) as? List<*> ?: return false
		return reactions.any { r ->
			if (r == null) return@any false
			val key = r.javaClass.getMethod("getKey").invoke(r) as? String
			if (key != reaction) return@any false
			val senders = r.javaClass.getMethod("getSenders").invoke(r) as? List<*> ?: return@any false
			senders.any { s ->
				try {
					s?.javaClass?.getMethod("getSenderId")?.invoke(s) == currentUserId
				} catch (e: Exception) {
					false
				}
			}
		}
	}

	private fun toggleReactionInternal(
		roomId: String,
		eventId: String,
		reaction: String,
		flightKey: String,
		existingRoom: Any? = null,
		existingTimeline: Any? = null,
		recoverOnAdded: Boolean = false,
	): Boolean? {
		val completed = AtomicBoolean(false)
		val outcome = AtomicReference<Result<Any?>>()
		val latch = CountDownLatch(1)
		val roomRef = AtomicReference<Any?>(existingRoom)
		val timelineRef = AtomicReference<Any?>(existingTimeline)

		val job: Any? = try {
			val jobKt = Class.forName("kotlinx.coroutines.JobKt")
			val jobMethod = jobKt.getMethod("Job", Class.forName("kotlinx.coroutines.Job"))
			jobMethod.invoke(null, null)
		} catch (e: Exception) {
			null
		}
		val coroutineContext: CoroutineContext = if (job is CoroutineContext) {
			job
		} else {
			EmptyCoroutineContext
		}
		fun cancelJob() {
			if (job != null) {
				try {
					val cancelMethod = job.javaClass.methods.firstOrNull {
						it.name == "cancel" &&
							it.parameterTypes.size == 1 &&
							CancellationException::class.java.isAssignableFrom(it.parameterTypes[0])
					}
					cancelMethod?.invoke(job, CancellationException("Reaction cancelled"))
				} catch (ignored: Exception) {}
			}
		}

		fun performRecovery() {
			val recoveryDone = AtomicBoolean(false)
			fun finishRecovery() {
				if (!recoveryDone.compareAndSet(false, true)) return
				try {
					inFlightReactions.remove(flightKey)
					closeQuietly(timelineRef.get())
					closeQuietly(roomRef.get())
				} finally {
					outcome.set(Result.success(true))
					latch.countDown()
				}
			}

			try {
				val loadedTimeline = timelineRef.get()
				if (loadedTimeline == null) {
					finishRecovery()
					return
				}
				val eventIdClass = Class.forName(EVENT_ID_CLASS_NAME)
				val eventIdObj = eventIdClass.getConstructor(String::class.java).newInstance(eventId)
				val toggleReactionMethod = loadedTimeline.javaClass.getMethod(
					"toggleReaction",
					Class.forName(EVENT_OR_TRANSACTION_ID_CLASS_NAME),
					String::class.java,
					Continuation::class.java,
				)
				val recoveryContinuation = object : Continuation<Any?> {
					override val context: CoroutineContext = EmptyCoroutineContext
					override fun resumeWith(result: Result<Any?>) {
						finishRecovery()
					}
				}
				val recoveryInvokeResult = toggleReactionMethod.invoke(
					loadedTimeline,
					eventIdObj,
					reaction,
					recoveryContinuation,
				)
				if (recoveryInvokeResult !== COROUTINE_SUSPENDED) {
					finishRecovery()
				}
			} catch (t: Throwable) {
				finishRecovery()
			}
		}

		fun complete(result: Result<Any?>?) {
			if (!completed.compareAndSet(false, true)) return
			if (recoverOnAdded && result?.getOrNull() == true) {
				performRecovery()
			} else {
				try {
					inFlightReactions.remove(flightKey)
					closeQuietly(timelineRef.get())
					closeQuietly(roomRef.get())
				} finally {
					if (result != null) outcome.set(result)
					latch.countDown()
				}
			}
		}

		val continuation = object : Continuation<Any?> {
			override val context: CoroutineContext = coroutineContext
			override fun resumeWith(result: Result<Any?>) {
				complete(result)
			}
		}

		var suspended = false
		return try {
			synchronized(this) {
				val client = loginClient ?: return null
				val loadedRoom = existingRoom ?: (
					client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
						?: throw SnapshotAdapterFailure()
					)
				val membership = loadedRoom.javaClass.getMethod("membership").invoke(loadedRoom) as? Enum<*>
				if (membership?.name != "JOINED") {
					closeQuietly(loadedRoom)
					inFlightReactions.remove(flightKey)
					return null
				}
				roomRef.set(loadedRoom)
				val loadedTimeline = existingTimeline ?: (
					invokeCloseableValue(loadedRoom, "timeline", emptyArray(), emptyArray(), ::closeQuietly)
					)
				timelineRef.set(loadedTimeline)

				val eventIdClass = Class.forName(EVENT_ID_CLASS_NAME)
				val eventIdObj = eventIdClass.getConstructor(String::class.java).newInstance(eventId)

				val toggleReactionMethod = loadedTimeline.javaClass.getMethod(
					"toggleReaction",
					Class.forName(EVENT_OR_TRANSACTION_ID_CLASS_NAME),
					String::class.java,
					Continuation::class.java,
				)

				val invokeResult = toggleReactionMethod.invoke(
					loadedTimeline,
					eventIdObj,
					reaction,
					continuation,
				)

				if (invokeResult === COROUTINE_SUSPENDED) {
					suspended = true
				} else {
					val added = invokeResult as? Boolean ?: true
					complete(Result.success(added))
					if (!recoverOnAdded || !added) {
						return added
					}
					suspended = true
				}
			}

			val completedInTime = try {
				latch.await(discoveryTimeoutMs, TimeUnit.MILLISECONDS)
			} catch (e: InterruptedException) {
				Thread.currentThread().interrupt()
				cancelJob()
				return null
			}

			if (!completedInTime) {
				cancelJob()
				return null
			}

			val result = outcome.get() ?: return null
			if (result.isFailure) return null
			result.getOrNull() as? Boolean
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			cancelJob()
			null
		} catch (e: Exception) {
			null
		} catch (e: LinkageError) {
			null
		} finally {
			if (!suspended) {
				complete(null)
			}
		}
	}

	/** Uploads one image and awaits SDK completion; cancels an abandoned join before closing it. */
	@Synchronized
	override fun sendImageMessage(
		roomId: String,
		imageBytes: ByteArray,
		fileName: String,
		mimeType: String,
	): Boolean = sendAttachment(roomId, imageBytes, fileName, mimeType, true)

	// Both SDK calls return an owned join handle. Await join, cancel on failure, then release
	// the handle, metadata, timeline and room. UploadSource.Data creates no temporary file.
	private fun sendAttachment(
		roomId: String,
		bytes: ByteArray,
		fileName: String,
		mimeType: String,
		image: Boolean,
	): Boolean {
		val cap = if (image) ConnectorImageSender.MAX_IMAGE_BYTES else ConnectorFileSender.MAX_FILE_BYTES
		if (bytes.isEmpty() ||
			bytes.size > cap ||
			(image && !mimeType.startsWith("image/")) ||
			(!image && !mimeType.matches(Regex("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+"))) ||
			fileName.isBlank() ||
			roomId.isBlank()
		) {
			return false
		}
		val client = loginClient ?: return false
		var room: Any? = null
		var timeline: Any? = null
		var attachmentInfo: Any? = null
		var joinHandle: Any? = null
		var completed = false
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
				?: throw SnapshotAdapterFailure()
			val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
			val encryption = room.javaClass.getMethod("encryptionState").invoke(room) as? Enum<*>
			if (membership?.name != "JOINED" || encryption?.name != "NOT_ENCRYPTED") return false
			val loadedTimeline =
				invokeCloseableValue(room, "timeline", emptyArray(), emptyArray(), ::closeQuietly)
			timeline = loadedTimeline
			val uploadSourceClass = Class.forName(UPLOAD_SOURCE_CLASS_NAME)
			val uploadSource = Class.forName(UPLOAD_SOURCE_DATA_CLASS_NAME)
				.getConstructor(ByteArray::class.java, String::class.java)
				.newInstance(bytes, fileName)
			val uploadParameters = Class.forName(UPLOAD_PARAMETERS_CLASS_NAME)
				.getConstructor(
					uploadSourceClass,
					String::class.java,
					Class.forName(FORMATTED_BODY_CLASS_NAME),
					Class.forName(MENTIONS_CLASS_NAME),
					String::class.java,
					String::class.java,
				)
				.newInstance(uploadSource, null, null, null, null, null)
			val uLongClass = Class.forName(ULONG_CLASS_NAME)
			val createdInfo = if (image) {
				Class.forName(IMAGE_INFO_CLASS_NAME)
					.getConstructor(
						uLongClass,
						uLongClass,
						String::class.java,
						uLongClass,
						Class.forName(THUMBNAIL_INFO_CLASS_NAME),
						Class.forName(MEDIA_SOURCE_CLASS_NAME),
						String::class.java,
						java.lang.Boolean::class.java,
						Class.forName(DEFAULT_CONSTRUCTOR_MARKER_CLASS_NAME),
					)
					.newInstance(null, null, mimeType, bytes.size.toULong(), null, null, null, null, null)
			} else {
				Class.forName("org.matrix.rustcomponents.sdk.FileInfo")
					.getConstructor(
						String::class.java,
						uLongClass,
						Class.forName(THUMBNAIL_INFO_CLASS_NAME),
						Class.forName(MEDIA_SOURCE_CLASS_NAME),
						Class.forName(DEFAULT_CONSTRUCTOR_MARKER_CLASS_NAME),
					)
					.newInstance(mimeType, bytes.size.toULong(), null, null, null)
			}
			attachmentInfo = createdInfo
			val createdJoinHandle = if (image) {
				loadedTimeline.javaClass
					.getMethod(
						"sendImage",
						Class.forName(UPLOAD_PARAMETERS_CLASS_NAME),
						uploadSourceClass,
						Class.forName(IMAGE_INFO_CLASS_NAME),
					)
					.invoke(loadedTimeline, uploadParameters, null, createdInfo)
			} else {
				loadedTimeline.javaClass.getMethod(
					"sendFile",
					Class.forName(UPLOAD_PARAMETERS_CLASS_NAME),
					createdInfo.javaClass,
				).invoke(loadedTimeline, uploadParameters, createdInfo)
			}
			if (createdJoinHandle == null) throw SnapshotAdapterFailure()
			joinHandle = createdJoinHandle
			invokeUnit(createdJoinHandle, "join", emptyArray(), emptyArray())
			completed = true
			true
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			false
		} catch (e: Exception) {
			if (isUnauthorized(e)) handleSessionExpired()
			false
		} catch (e: LinkageError) {
			false
		} finally {
			if (!completed && joinHandle != null) {
				try {
					joinHandle.javaClass.getMethod("cancel").invoke(joinHandle)
				} catch (ignored: Exception) {
				}
			}
			closeQuietly(joinHandle)
			destroyQuietly(attachmentInfo)
			closeQuietly(timeline)
			closeQuietly(room)
		}
	}

	private fun createTimelineListener(listenerClass: Class<*>, onUpdate: (Any?) -> Unit): Any =
		Proxy.newProxyInstance(
			listenerClass.classLoader,
			arrayOf(listenerClass),
		) { proxy, method, arguments ->
			when (method.name) {
				"onUpdate" -> {
					onUpdate(arguments?.firstOrNull())
					null
				}
				"equals" -> proxy === arguments?.firstOrNull()
				"hashCode" -> System.identityHashCode(proxy)
				"toString" -> "MatrixTimelineListener"
				else -> null
			}
		}

	private fun readTimelineSnapshot(
		timeline: Any,
		listenerClass: Class<*>,
	): List<MatrixMessageSnapshot> {
		val update = TimelineSnapshotUpdate()
		val listener = createTimelineListener(listenerClass) { argument ->
			update.onUpdate(argument)
		}
		var listenerTask: Any? = null
		return try {
			listenerTask = invokeCloseableValue(
				timeline,
				"addListener",
				arrayOf(listenerClass),
				arrayOf(listener),
				::cancelAndCloseQuietly,
			)
			update.await(discoveryTimeoutMs)
		} finally {
			cancelAndCloseQuietly(listenerTask)
		}
	}

	private inner class TimelineSnapshotUpdate {
		private val stopped = AtomicBoolean(false)
		private val outcome = AtomicReference<Result<List<MatrixMessageSnapshot>>>()
		private val latch = CountDownLatch(1)

		fun onUpdate(argument: Any?): Any? {
			val diffs = try {
				(argument as? List<*>)?.map { it ?: throw SnapshotAdapterFailure() }
					?: throw SnapshotAdapterFailure()
			} catch (e: Exception) {
				publish(Result.failure(e), emptyList())
				return null
			}
			if (stopped.get()) {
				diffs.forEach(::destroyQuietly)
				return null
			}
			val result = try {
				val rawSnapshots = reduceTimelineDiffs(diffs).mapNotNull(::toMessageSnapshot)
				Result.success(applyReceiptStates(rawSnapshots))
			} catch (e: Exception) {
				Result.failure(e)
			} catch (e: LinkageError) {
				Result.failure(e)
			}
			publish(result, diffs)
			return null
		}

		private fun publish(result: Result<List<MatrixMessageSnapshot>>, diffs: List<Any>) {
			diffs.forEach(::destroyQuietly)
			if (stopped.compareAndSet(false, true)) {
				outcome.set(result)
				latch.countDown()
			}
		}

		fun await(timeoutMs: Long): List<MatrixMessageSnapshot> {
			if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
				stopped.set(true)
				throw SnapshotAdapterFailure()
			}
			return (outcome.get() ?: throw SnapshotAdapterFailure()).getOrThrow()
		}
	}

	private fun applyReceiptStates(
		snapshots: List<MatrixMessageSnapshot>,
	): List<MatrixMessageSnapshot> {
		if (snapshots.isEmpty()) return emptyList()
		val latestPeerReadIndex = snapshots.indexOfLast { it.hasPeerReceipt }
		if (latestPeerReadIndex == -1) {
			return snapshots
		}
		return snapshots.mapIndexed { index, snapshot ->
			if (snapshot.isOutgoing) {
				val state = if (index <= latestPeerReadIndex) {
					ConnectorMessageReceiptState.READ
				} else {
					ConnectorMessageReceiptState.UNREAD
				}
				snapshot.copy(receiptState = state)
			} else {
				snapshot
			}
		}
	}

	/** The last [limit] messages, with the event rows among them not counted. */
	private fun takeRecent(
		snapshots: List<MatrixMessageSnapshot>,
		limit: Int,
	): List<MatrixMessageSnapshot> {
		var remaining = limit
		var start = snapshots.size
		while (start > 0 && remaining > 0) {
			if (snapshots[--start].type.isMessage) remaining--
		}
		return snapshots.subList(start, snapshots.size).toList()
	}

	/** Null for every change other than a join, leave, invite or removal. */
	private fun toMembershipSnapshot(event: Any, eventId: Any, content: Any): MatrixMessageSnapshot? {
		fun read(target: Any, getter: String) = target.javaClass.getMethod(getter).invoke(target)
		val change = when ((read(content, "getChange") as? Enum<*>)?.name) {
			"JOINED", "INVITATION_ACCEPTED" -> ConnectorMembershipChange.JOINED
			"LEFT" -> ConnectorMembershipChange.LEFT
			"INVITED", "KNOCK_ACCEPTED" -> ConnectorMembershipChange.INVITED
			"KICKED", "KICKED_AND_BANNED" -> ConnectorMembershipChange.REMOVED
			else -> return null
		}
		val userId = read(content, "getUserId") as String
		val name = (read(content, "getUserDisplayName") as? String)
			?.let(::sanitizeMemberDisplayName)?.takeIf { it.isNotBlank() }
		val timestamp = read(event, TIMESTAMP_GETTER_NAME) as Long
		// Never outgoing and no receipt, so own-message read states are unaffected.
		return MatrixMessageSnapshot(
			eventId = read(eventId, "getEventId") as String,
			senderId = userId,
			bodyText = name ?: userId,
			originServerTimestampSeconds = (timestamp.toULong() / 1_000uL).toLong(),
			isOutgoing = false,
			type = ConnectorMessageType.MEMBERSHIP,
			membershipChange = change,
		)
	}

	private fun deduplicateSnapshots(
		snapshots: List<MatrixMessageSnapshot>,
	): List<MatrixMessageSnapshot> {
		if (snapshots.isEmpty()) return emptyList()
		val deduplicated = LinkedHashMap<String, MatrixMessageSnapshot>()
		for (snapshot in snapshots) {
			val existing = deduplicated[snapshot.eventId]
			deduplicated[snapshot.eventId] = if (existing == null) {
				snapshot
			} else {
				mergeSnapshots(existing, snapshot)
			}
		}
		return applyReceiptStates(deduplicated.values.toList())
	}

	private fun mergeSnapshots(
		first: MatrixMessageSnapshot,
		second: MatrixMessageSnapshot,
	): MatrixMessageSnapshot {
		val hasPeerReceipt = first.hasPeerReceipt || second.hasPeerReceipt
		val receiptState = when {
			second.receiptState == ConnectorMessageReceiptState.READ ||
				first.receiptState == ConnectorMessageReceiptState.READ ->
				ConnectorMessageReceiptState.READ
			second.receiptState == ConnectorMessageReceiptState.UNREAD ||
				first.receiptState == ConnectorMessageReceiptState.UNREAD ->
				ConnectorMessageReceiptState.UNREAD
			else -> ConnectorMessageReceiptState.UNKNOWN
		}
		if (first.type == ConnectorMessageType.DELETED ||
			second.type == ConnectorMessageType.DELETED
		) {
			val deletedBase = if (second.type == ConnectorMessageType.DELETED) second else first
			val senderDisplayName =
				deletedBase.senderDisplayName ?: first.senderDisplayName ?: second.senderDisplayName
			return deletedBase.copy(
				bodyText = "",
				type = ConnectorMessageType.DELETED,
				isEdited = false,
				attachment = null,
				reactions = emptyList(),
				receiptState = receiptState,
				hasPeerReceipt = hasPeerReceipt,
				senderDisplayName = senderDisplayName,
				isEmote = false,
				isHighlighted = false,
				isNotice = false,
				isLocation = false,
				locationUri = null,
				replyReference = null,
				threadRootId = null,
			)
		}
		val base = when {
			first.isEdited && !second.isEdited -> first
			!first.isEdited && second.isEdited -> second
			else -> second
		}
		val attachment = if (base == first) {
			first.attachment ?: second.attachment
		} else {
			second.attachment ?: first.attachment
		}
		val isReply = second.isReply || first.isReply
		val senderDisplayName =
			base.senderDisplayName ?: first.senderDisplayName ?: second.senderDisplayName
		val isEmote = base.isEmote || first.isEmote || second.isEmote
		return base.copy(
			reactions = base.reactions,
			attachment = attachment,
			isReply = isReply,
			replyReference = base.replyReference ?: first.replyReference ?: second.replyReference,
			threadRootId = base.threadRootId ?: first.threadRootId ?: second.threadRootId,
			receiptState = receiptState,
			hasPeerReceipt = hasPeerReceipt,
			senderDisplayName = senderDisplayName,
			isEmote = isEmote,
		)
	}

	override fun getMediaThumbnail(
		attachment: ConnectorAttachmentMetadata,
		width: Int,
		height: Int,
	): ByteArray? {
		if (width <= 0 || height <= 0) return null
		val (client, generation) = synchronized(this) {
			val gen = synchronized(lifecycleLock) { activeGeneration }
			Pair(loginClient, gen)
		}
		if (client == null || generation == null) return null

		val sourceJson = attachment.thumbnailSourceJson // encrypted originals: no full-res fetch
			?: attachment.mediaSourceJson?.also { if ("\"key\"" in it) return null }
		val sourceUrl = attachment.thumbnailUri ?: attachment.uri
		if (sourceJson.isNullOrBlank() && sourceUrl.isNullOrBlank()) return null

		var mediaSource: Any? = null
		return try {
			val mediaSourceClass = Class.forName(MEDIA_SOURCE_CLASS_NAME)
			mediaSource = createMediaSource(mediaSourceClass, sourceJson, sourceUrl) ?: return null
			val method = client.javaClass.methods.firstOrNull {
				it.name.startsWith("getMediaThumbnail") && it.parameterTypes.size == 4
			} ?: return null
			val outcome = AtomicReference<Result<Any?>>()
			val latch = CountDownLatch(1)
			val continuation = object : Continuation<Any?> {
				override val context: CoroutineContext = EmptyCoroutineContext
				override fun resumeWith(result: Result<Any?>) {
					outcome.set(result)
					latch.countDown()
				}
			}
			val invokeResult = method.invoke(
				client,
				mediaSource,
				width.toLong(),
				height.toLong(),
				continuation,
			)
			val resultBytes = if (invokeResult !== COROUTINE_SUSPENDED) {
				invokeResult as? ByteArray
			} else {
				if (!latch.await(discoveryTimeoutMs, TimeUnit.MILLISECONDS)) return null
				outcome.get()?.getOrNull() as? ByteArray
			}
			val isCurrent = synchronized(lifecycleLock) { activeGeneration === generation }
			if (!isCurrent) null else resultBytes
		} catch (e: Exception) {
			null
		} finally {
			destroyQuietly(mediaSource)
		}
	}

	override fun getMediaThumbnail(mediaUrl: String, width: Int, height: Int): ByteArray? =
		getMediaThumbnail(ConnectorAttachmentMetadata(uri = mediaUrl), width, height)

	private val decryptionRetries = mutableMapOf<Any, Pair<String, (String) -> Boolean>>()

	override fun retryDecryption(roomId: String, sessionId: String): Boolean {
		if (sessionId.isBlank()) return false
		val retries = synchronized(lifecycleLock) {
			decryptionRetries.values.filter { it.first == roomId }.map { it.second }
		}
		var accepted = false
		retries.forEach { if (it(sessionId)) accepted = true }
		return accepted
	}

	@Synchronized
	override fun observeRoom(roomId: String, onUpdate: () -> Unit): RoomSubscription? {
		if (roomId.isBlank()) return null
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		val client = loginClient ?: return null
		var room: Any? = null
		var timeline: Any? = null
		var listenerTask: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
				?: throw SnapshotAdapterFailure()
			val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
			if (membership?.name != "JOINED") {
				closeQuietly(room)
				return null
			}
			val loadedTimeline =
				invokeCloseableValue(room, "timeline", emptyArray(), emptyArray(), ::closeQuietly)
			timeline = loadedTimeline
			val initialDelivered = AtomicBoolean(false)
			val subscriptionCancelled = AtomicBoolean(false)
			val listenerClass = Class.forName(TIMELINE_LISTENER_CLASS_NAME)
			val listener = createTimelineListener(listenerClass) { argument ->
				val diffs = try {
					(argument as? List<*>)?.mapNotNull { it } ?: emptyList()
				} catch (e: Exception) {
					emptyList<Any>()
				}
				try {
					if (subscriptionCancelled.get()) return@createTimelineListener
					val current = synchronized(lifecycleLock) { activeGeneration === generation }
					if (!current) return@createTimelineListener
					if (initialDelivered.compareAndSet(false, true)) {
						return@createTimelineListener
					}
					if (diffs.isNotEmpty()) {
						onUpdate()
					}
				} finally {
					diffs.forEach(::destroyQuietly)
				}
			}
			val createdTask = invokeCloseableValue(
				loadedTimeline,
				"addListener",
				arrayOf(listenerClass),
				arrayOf(listener),
				::cancelAndCloseQuietly,
			)
			listenerTask = createdTask
			val retainedRoom = room
			val retainedTimeline = timeline
			val sub = object : RoomSubscription {
				override fun cancel() {
					if (!subscriptionCancelled.compareAndSet(false, true)) return
					synchronized(lifecycleLock) {
						activeRoomSubscriptions.remove(this)
						decryptionRetries.remove(this)
					}
					releaseRoomSync()
					cancelAndCloseQuietly(createdTask)
					synchronized(subscriptionCancelled) { closeQuietly(retainedTimeline) }
					closeQuietly(retainedRoom)
				}

				override fun close() = cancel()
			}
			acquireRoomSync(client)
			val current = synchronized(lifecycleLock) {
				(activeGeneration === generation).also { current ->
					if (current) {
						activeRoomSubscriptions.add(sub)
						decryptionRetries[sub] = roomId to { sessionId ->
							synchronized(subscriptionCancelled) {
								if (subscriptionCancelled.get()) {
									false
								} else {
									try {
										loadedTimeline.javaClass.getMethod("retryDecryption", List::class.java)
											.invoke(loadedTimeline, listOf(sessionId))
										true
									} catch (_: Exception) {
										false
									} catch (_: LinkageError) {
										false
									}
								}
							}
						}
					}
				}
			}
			if (!current) {
				// Native teardown must run outside lifecycleLock (see saveSession).
				sub.cancel()
				return null
			}
			sub
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			cancelAndCloseQuietly(listenerTask)
			closeQuietly(timeline)
			closeQuietly(room)
			null
		} catch (e: Exception) {
			cancelAndCloseQuietly(listenerTask)
			closeQuietly(timeline)
			closeQuietly(room)
			null
		} catch (e: LinkageError) {
			cancelAndCloseQuietly(listenerTask)
			closeQuietly(timeline)
			closeQuietly(room)
			null
		}
	}

	private fun acquireRoomSync(client: Any) {
		synchronized(roomSyncLock) {
			roomSyncHolders++
			if (roomSyncService != null) return
			var service: Any? = null
			try {
				val builderMethod = client.javaClass.methods.firstOrNull {
					it.name == "syncService" && it.parameterTypes.isEmpty()
				} ?: return
				val builder = builderMethod.invoke(client)
				service =
					invokeCloseableValue(builder, "finish", emptyArray(), emptyArray(), ::closeQuietly)
				invokeUnit(service, "start", emptyArray(), emptyArray())
				roomSyncService = service
			} catch (e: InterruptedException) {
				Thread.currentThread().interrupt()
				closeQuietly(service)
			} catch (e: Exception) {
				closeQuietly(service)
			} catch (e: LinkageError) {
				closeQuietly(service)
			}
		}
	}

	private fun releaseRoomSync() {
		val service = synchronized(roomSyncLock) {
			if (roomSyncHolders > 0) roomSyncHolders--
			if (roomSyncHolders == 0) roomSyncService.also { roomSyncService = null } else null
		} ?: return
		try {
			invokeUnit(service, "stop", emptyArray(), emptyArray())
		} catch (e: Exception) {
			// Closing below still releases the native handle.
		} catch (e: LinkageError) {
		}
		closeQuietly(service)
	}

	// Caller holds lifecycleLock. Only detaches; the native teardown happens in
	// cancelRoomSubscriptions after the lock is released, because a native cancel/close may
	// wait for an in-flight listener callback that itself takes lifecycleLock.
	private fun detachRoomSubscriptions(): List<RoomSubscription> {
		val detached = activeRoomSubscriptions.toList()
		activeRoomSubscriptions.clear()
		decryptionRetries.clear()
		return detached
	}

	private fun cancelRoomSubscriptions(subscriptions: List<RoomSubscription>) {
		subscriptions.forEach { it.cancel() }
	}

	private fun detachTypingSubscriptions(): List<TypingSubscription> {
		val detached = activeTypingSubscriptions.toList()
		activeTypingSubscriptions.clear()
		return detached
	}

	private fun cancelTypingSubscriptions(subscriptions: List<TypingSubscription>) {
		subscriptions.forEach { it.cancel() }
	}

	private fun detachVerificationSessions(): List<MatrixVerificationSessionHandle> {
		val detached = activeVerificationSessions.toList()
		activeVerificationSessions.clear()
		return detached
	}

	private fun cancelVerificationSessions(sessions: List<MatrixVerificationSessionHandle>) {
		sessions.forEach { it.cancel() }
	}

	@Synchronized
	override fun observeTyping(
		roomId: String,
		onTypingChanged: (isTyping: Boolean) -> Unit,
	): TypingSubscription? {
		if (roomId.isBlank()) return null
		val generation = synchronized(lifecycleLock) { activeGeneration } ?: return null
		val client = loginClient ?: return null
		var room: Any? = null
		var listenerTask: Any? = null
		return try {
			room = client.javaClass.getMethod("getRoom", String::class.java).invoke(client, roomId)
				?: throw SnapshotAdapterFailure()
			val membership = room.javaClass.getMethod("membership").invoke(room) as? Enum<*>
			if (membership?.name != "JOINED") {
				closeQuietly(room)
				return null
			}
			val currentUserId = try {
				client.javaClass.getMethod("userId").invoke(client) as? String
			} catch (e: Exception) {
				null
			}
			val subscriptionCancelled = AtomicBoolean(false)
			val listenerClass = Class.forName(TYPING_NOTIFICATIONS_LISTENER_CLASS_NAME)
			val listener = createTypingNotificationsListener(listenerClass) { argument ->
				val userIds = try {
					(argument as? List<*>)?.filterIsInstance<String>() ?: emptyList()
				} catch (e: Exception) {
					emptyList<String>()
				}
				if (subscriptionCancelled.get()) return@createTypingNotificationsListener
				val current = synchronized(lifecycleLock) { activeGeneration === generation }
				if (!current) return@createTypingNotificationsListener
				val peerTyping = userIds.any { it.isNotBlank() && it != currentUserId }
				onTypingChanged(peerTyping)
			}
			val createdTask = room.javaClass.getMethod(
				"subscribeToTypingNotifications",
				listenerClass,
			).invoke(room, listener)
			listenerTask = createdTask
			val retainedRoom = room
			val sub = object : TypingSubscription {
				override fun cancel() {
					if (!subscriptionCancelled.compareAndSet(false, true)) return
					synchronized(lifecycleLock) { activeTypingSubscriptions.remove(this) }
					cancelAndCloseQuietly(createdTask)
					closeQuietly(retainedRoom)
				}

				override fun close() = cancel()
			}
			val current = synchronized(lifecycleLock) {
				(activeGeneration === generation).also { if (it) activeTypingSubscriptions.add(sub) }
			}
			if (!current) {
				sub.cancel()
				return null
			}
			sub
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
			cancelAndCloseQuietly(listenerTask)
			closeQuietly(room)
			null
		} catch (e: Exception) {
			cancelAndCloseQuietly(listenerTask)
			closeQuietly(room)
			null
		} catch (e: LinkageError) {
			cancelAndCloseQuietly(listenerTask)
			closeQuietly(room)
			null
		}
	}

	private fun createTypingNotificationsListener(
		listenerClass: Class<*>,
		onCall: (Any?) -> Unit,
	): Any = Proxy.newProxyInstance(
		listenerClass.classLoader,
		arrayOf(listenerClass),
	) { proxy, method, arguments ->
		when (method.name) {
			"call" -> {
				onCall(arguments?.firstOrNull())
				null
			}
			"equals" -> proxy === arguments?.firstOrNull()
			"hashCode" -> System.identityHashCode(proxy)
			"toString" -> "MatrixTypingNotificationsListener"
			else -> null
		}
	}

	private fun reduceTimelineDiffs(diffs: List<Any>): List<Any> {
		val items = ArrayList<Any>()
		for (diff in diffs) {
			when (diff.javaClass.simpleName) {
				"Append" -> items.addAll(readTimelineItems(diff, "getValues"))
				"Clear" -> items.clear()
				"Insert" -> items.add(
					readTimelineIndex(diff, "getIndex-pVg5ArA", items.size, true),
					readTimelineItem(diff),
				)
				"PopBack" -> items.removeAt(items.lastIndexOrFailure())
				"PopFront" -> items.removeAt(items.firstIndexOrFailure())
				"PushBack" -> items.add(readTimelineItem(diff))
				"PushFront" -> items.add(0, readTimelineItem(diff))
				"Remove" -> items.removeAt(readTimelineIndex(diff, "getIndex-pVg5ArA", items.size, false))
				"Reset" -> {
					items.clear()
					items.addAll(readTimelineItems(diff, "getValues"))
				}
				"Set" -> items[readTimelineIndex(diff, "getIndex-pVg5ArA", items.size, false)] =
					readTimelineItem(diff)
				"Truncate" -> {
					val length = readUnsignedInt(diff, "getLength-pVg5ArA")
					if (length < items.size) items.subList(length, items.size).clear()
				}
				else -> throw SnapshotAdapterFailure()
			}
		}
		return items
	}

	private fun readTimelineItems(diff: Any, methodName: String): List<Any> {
		val values = diff.javaClass.getMethod(methodName).invoke(diff) as? List<*>
			?: throw SnapshotAdapterFailure()
		return values.map { it ?: throw SnapshotAdapterFailure() }
	}

	private fun readTimelineItem(diff: Any): Any =
		diff.javaClass.getMethod("getValue").invoke(diff) ?: throw SnapshotAdapterFailure()

	private fun readTimelineIndex(diff: Any, methodName: String, size: Int, allowEnd: Boolean): Int {
		val index = readUnsignedInt(diff, methodName)
		val valid = if (allowEnd) index <= size else index < size
		if (!valid) throw SnapshotAdapterFailure()
		return index
	}

	private fun readUnsignedInt(target: Any, methodName: String): Int {
		val raw = target.javaClass.getMethod(methodName).invoke(target) as? Int
			?: throw SnapshotAdapterFailure()
		if (raw < 0) throw SnapshotAdapterFailure()
		return raw
	}

	private fun List<Any>.lastIndexOrFailure(): Int =
		lastIndex.takeIf { it >= 0 } ?: throw SnapshotAdapterFailure()

	private fun List<Any>.firstIndexOrFailure(): Int =
		if (isEmpty()) throw SnapshotAdapterFailure() else 0

	private fun readReactionSummaries(
		msgLike: Any,
		currentUserId: String? = null,
	): List<ConnectorReactionSummary> {
		val reactions = msgLike.javaClass.getMethod("getReactions").invoke(msgLike) as? List<*>
			?: throw SnapshotAdapterFailure()
		return reactions.mapNotNull { reaction ->
			reaction ?: throw SnapshotAdapterFailure()
			val key = reaction.javaClass.getMethod("getKey").invoke(reaction) as? String
				?: throw SnapshotAdapterFailure()
			val senders = reaction.javaClass.getMethod("getSenders").invoke(reaction) as? List<*>
				?: throw SnapshotAdapterFailure()
			if (key.isEmpty() || senders.isEmpty()) {
				null
			} else {
				val isOwn = if (!currentUserId.isNullOrBlank()) {
					senders.any { sender ->
						try {
							sender?.javaClass?.getMethod("getSenderId")?.invoke(sender) == currentUserId
						} catch (ignored: Exception) {
							false
						}
					}
				} else {
					false
				}
				val senderIds = senders.take(ConnectorReactionSummary.MAX_SENDERS).mapNotNull { sender ->
					try {
						(sender?.javaClass?.getMethod("getSenderId")?.invoke(sender) as? String)
							?.takeIf { it.isNotBlank() }
					} catch (ignored: Exception) {
						null
					}
				}
				ConnectorReactionSummary(key, senders.size, isOwn, senderIds)
			}
		}
	}

	private fun hasPeerReadReceipt(event: Any, currentUserId: String?): Boolean {
		if (currentUserId.isNullOrBlank()) return false
		return try {
			val receipts = event.javaClass.getMethod("getReadReceipts").invoke(event) as? Map<*, *>
				?: return false
			receipts.keys.any { key ->
				key is String && key.isNotBlank() && key != currentUserId
			}
		} catch (ignored: Exception) {
			false
		}
	}

	private fun readThreadRoot(msgLike: Any): String? = try {
		(msgLike.javaClass.getMethod("getThreadRoot").invoke(msgLike) as? String)
			?.takeIf { it.isNotBlank() }
	} catch (_: Exception) {
		null
	}

	private fun readReplyReference(reply: Any?): ConnectorReplyReference? {
		if (reply == null) return null
		return try {
			val id = reply.javaClass.getMethod("eventId").invoke(reply) as? String
			if (id.isNullOrBlank()) return null
			val details = try {
				reply.javaClass.getMethod("event").invoke(reply)
			} catch (_: Exception) {
				null
			}
			val preview = try {
				if (details?.javaClass?.simpleName != "Ready") {
					null
				} else {
					val content = details.javaClass.getMethod("getContent").invoke(details)
					if (content.javaClass.simpleName != "MsgLike") {
						null
					} else {
						val msg = content.javaClass.getMethod("getContent").invoke(content)
						val kind = msg.javaClass.getMethod("getKind").invoke(msg)
						if (kind.javaClass.simpleName != "Message") {
							null
						} else {
							val message = kind.javaClass.getMethod("getContent").invoke(kind)
							(message.javaClass.getMethod("getBody").invoke(message) as? String)
								?.trim()?.take(280)?.takeIf { it.isNotEmpty() }
						}
					}
				}
			} catch (_: Exception) {
				null
			} finally {
				destroyQuietly(details)
			}
			ConnectorReplyReference(id, preview)
		} catch (_: Exception) {
			null
		}
	}

	private fun toMessageSnapshot(timelineItem: Any): MatrixMessageSnapshot? {
		val event = timelineItem.javaClass.getMethod("asEvent").invoke(timelineItem) ?: return null
		return try {
			val eventClass = event.javaClass
			val identifier = eventClass.getMethod("getEventOrTransactionId").invoke(event)
			if (identifier.javaClass.simpleName != "EventId") return null
			val content = eventClass.getMethod("getContent").invoke(event)
			if (content.javaClass.simpleName == "RoomMembership") {
				return toMembershipSnapshot(event, identifier, content)
			}
			// Nothing inside a call event is read, only that it happened, who sent it and when.
			if (content.javaClass.simpleName in setOf("CallInvite", "RtcNotification")) {
				val timestamp = eventClass.getMethod(TIMESTAMP_GETTER_NAME).invoke(event) as Long
				val profile = eventClass.getMethod("getSenderProfile").invoke(event)
				return MatrixMessageSnapshot(
					eventId = identifier.javaClass.getMethod("getEventId").invoke(identifier) as String,
					senderId = eventClass.getMethod("getSender").invoke(event) as String,
					bodyText = "",
					originServerTimestampSeconds = (timestamp.toULong() / 1_000uL).toLong(),
					isOutgoing = eventClass.getMethod("isOwn").invoke(event) as Boolean,
					type = ConnectorMessageType.CALL,
					senderDisplayName = readSenderDisplayName(profile),
				)
			}
			if (content.javaClass.simpleName != "MsgLike") return null
			val msgLike = content.javaClass.getMethod("getContent").invoke(content)
			val kind = msgLike.javaClass.getMethod("getKind").invoke(msgLike)
			val currentUserId = try {
				loginClient?.let { it.javaClass.getMethod("userId").invoke(it) as? String }
			} catch (ignored: Exception) {
				null
			}
			val threadRootId = readThreadRoot(msgLike)
			val hasPeerReceipt = hasPeerReadReceipt(event, currentUserId)
			val senderDisplayName = try {
				readSenderDisplayName(eventClass.getMethod("getSenderProfile").invoke(event))
			} catch (_: Exception) {
				null
			}
			// sdk-android:26.08.05 exposes Redacted as a payload-free singleton.
			if (kind.javaClass.simpleName in setOf("Redacted", "UnableToDecrypt")) {
				val unable = kind.javaClass.simpleName == "UnableToDecrypt"
				val sessionId = if (unable) {
					val encrypted = kind.javaClass.getMethod("getMsg").invoke(kind)
					if (encrypted.javaClass.simpleName == "MegolmV1AesSha2") {
						encrypted.javaClass.getMethod("getSessionId").invoke(encrypted) as? String
					} else {
						null
					}
				} else {
					null
				}
				val timestamp = eventClass.getMethod(TIMESTAMP_GETTER_NAME).invoke(event) as Long
				return MatrixMessageSnapshot(
					eventId = identifier.javaClass.getMethod("getEventId").invoke(identifier) as String,
					senderId = eventClass.getMethod("getSender").invoke(event) as String,
					bodyText = "",
					originServerTimestampSeconds = (timestamp.toULong() / 1_000uL).toLong(),
					isOutgoing = eventClass.getMethod("isOwn").invoke(event) as Boolean,
					type = if (unable) ConnectorMessageType.UNDECRYPTABLE else ConnectorMessageType.DELETED,
					decryptionSessionId = sessionId,
					threadRootId = threadRootId.takeIf { unable },
					hasPeerReceipt = hasPeerReceipt,
					senderDisplayName = senderDisplayName,
					isEmote = false,
				)
			}
			// A sticker's body, info and media source are left untouched. Of a poll's votes only
			// the number per answer is kept.
			if (kind.javaClass.simpleName in setOf("Sticker", "Poll")) {
				val isPoll = kind.javaClass.simpleName == "Poll"
				val timestamp = eventClass.getMethod(TIMESTAMP_GETTER_NAME).invoke(event) as Long
				val inReplyTo = msgLike.javaClass.getMethod("getInReplyTo").invoke(msgLike)
				return MatrixMessageSnapshot(
					eventId = identifier.javaClass.getMethod("getEventId").invoke(identifier) as String,
					senderId = eventClass.getMethod("getSender").invoke(event) as String,
					bodyText = if (isPoll) {
						kind.javaClass.getMethod("getQuestion").invoke(kind) as String
					} else {
						""
					},
					originServerTimestampSeconds = (timestamp.toULong() / 1_000uL).toLong(),
					isOutgoing = eventClass.getMethod("isOwn").invoke(event) as Boolean,
					type = if (isPoll) ConnectorMessageType.POLL else ConnectorMessageType.STICKER,
					isEdited = isPoll &&
						kind.javaClass.getMethod("getHasBeenEdited").invoke(kind) as Boolean,
					isReply = inReplyTo != null,
					replyReference = readReplyReference(inReplyTo),
					threadRootId = threadRootId,
					reactions = readReactionSummaries(msgLike, currentUserId),
					hasPeerReceipt = hasPeerReceipt,
					senderDisplayName = senderDisplayName,
					poll = if (isPoll) readPoll(kind, currentUserId) else null,
				)
			}
			if (kind.javaClass.simpleName != "Message") return null
			val message = kind.javaClass.getMethod("getContent").invoke(kind)
			val messageType = message.javaClass.getMethod("getMsgType").invoke(message)
			val timestampMillis = eventClass.getMethod(TIMESTAMP_GETTER_NAME).invoke(event) as Long
			// getInReplyTo() is only used to check presence: msgLike's owning event.destroy()
			// below recursively destroys this entire nested content chain (documented in
			// mx007_m3_item2_timeline_scoping.md), so no separate destroy call is needed here,
			// consistent with message/kind/msgLike/content also being left undestroyed.
			val inReplyTo = msgLike.javaClass.getMethod("getInReplyTo").invoke(msgLike)
			val reactions = readReactionSummaries(msgLike, currentUserId)
			val rawTypeName = messageType.javaClass.simpleName
			val typeName = if (rawTypeName == "Companion") {
				messageType.javaClass.enclosingClass?.simpleName ?: rawTypeName
			} else {
				rawTypeName
			}
			val attachment = readAttachmentMetadata(messageType)
			val isEmote = typeName == "Emote"
			// sdk-android:26.08.05 has no EventTimelineItem highlight flag. Compare its
			// structured mentions with the authenticated user ID (never display-name text).
			val isOutgoing = eventClass.getMethod("isOwn").invoke(event) as Boolean
			val mentions = message.javaClass.getMethod("getMentions").invoke(message)
			val mentionedUsers = mentions?.javaClass?.getMethod("getUserIds")
				?.invoke(mentions) as? List<*>
			val isHighlighted = !isOutgoing &&
				!currentUserId.isNullOrBlank() &&
				mentionedUsers?.contains(currentUserId) == true
			MatrixMessageSnapshot(
				eventId = identifier.javaClass.getMethod("getEventId").invoke(identifier) as String,
				senderId = eventClass.getMethod("getSender").invoke(event) as String,
				bodyText = message.javaClass.getMethod("getBody").invoke(message) as String,
				originServerTimestampSeconds = (timestampMillis.toULong() / 1_000uL).toLong(),
				isOutgoing = isOutgoing,
				type = when (typeName) {
					"Image" -> ConnectorMessageType.PHOTO
					"Video", "Audio", "File", "Gallery" -> ConnectorMessageType.FILE
					else -> ConnectorMessageType.TEXT
				},
				isEdited = message.javaClass.getMethod("isEdited").invoke(message) as Boolean,
				isReply = inReplyTo != null,
				replyReference = readReplyReference(inReplyTo),
				threadRootId = threadRootId,
				reactions = reactions,
				attachment = attachment,
				hasPeerReceipt = hasPeerReceipt,
				senderDisplayName = senderDisplayName,
				isEmote = isEmote,
				isHighlighted = isHighlighted,
				isNotice = typeName == "Notice",
				isAudio = typeName == "Audio",
				isLocation = typeName == "Location",
				locationUri = if (typeName == "Location") readLocationUri(messageType) else null,
			)
		} finally {
			destroyQuietly(event)
		}
	}

	/** Null when the answers cannot be read, which leaves the row with its question only. */
	private fun readPoll(kind: Any, currentUserId: String?): ConnectorPoll? = try {
		val type = kind.javaClass
		// endTime is a Kotlin ULong, so its getter name carries a mangling suffix.
		val isEnded = type.methods
			.first { it.name.startsWith("getEndTime") && it.parameterTypes.isEmpty() }
			.invoke(kind) != null
		// Anything not explicitly disclosed keeps its counts hidden until the poll ends.
		val showVotes = isEnded ||
			(type.getMethod("getKind").invoke(kind) as Enum<*>).name == "DISCLOSED"
		val votes = type.getMethod("getVotes").invoke(kind) as Map<*, *>
		// A ULong as well. Anything but one selection leaves the poll read-only.
		val maxSelections = type.methods
			.first { it.name.startsWith("getMaxSelections") && it.parameterTypes.isEmpty() }
			.invoke(kind)
		val answers = (type.getMethod("getAnswers").invoke(kind) as List<*>)
			.take(MAX_POLL_ANSWERS)
			.map { answer ->
				val id = answer!!.javaClass.getMethod("getId").invoke(answer)
				val voters = votes[id] as? List<*>
				ConnectorPollAnswer(
					id = id as String,
					isOwn = currentUserId != null && voters?.contains(currentUserId) == true,
					text = answer.javaClass.getMethod("getText").invoke(answer) as String,
					votes = if (showVotes) {
						voters?.distinct()?.size ?: 0
					} else {
						null
					},
				)
			}
		ConnectorPoll(answers, isEnded, isSingleChoice = maxSelections == 1L)
	} catch (_: Exception) {
		null
	}

	private fun readSenderDisplayName(profile: Any?): String? = try {
		profile?.let {
			(it.javaClass.getMethod("getDisplayName").invoke(it) as? String)
				?.takeIf { name -> name.isNotBlank() }
		}
	} catch (_: Exception) {
		null
	}

	private fun readLocationUri(messageType: Any): String? = try {
		val content = messageType.javaClass.getMethod("getContent").invoke(messageType)
		content?.let { it.javaClass.getMethod("getGeoUri").invoke(it) as? String }
	} catch (e: Exception) {
		null
	}

	private fun readAttachmentMetadata(messageType: Any?): ConnectorAttachmentMetadata? {
		if (messageType == null) return null
		val rawTypeName = messageType.javaClass.simpleName
		val typeName = if (rawTypeName == "Companion") {
			messageType.javaClass.enclosingClass?.simpleName ?: rawTypeName
		} else {
			rawTypeName
		}
		if (typeName !in ATTACHMENT_TYPE_NAMES) return null
		return try {
			val contentMethod = messageType.javaClass.methods.firstOrNull {
				it.name == "getContent" && it.parameterTypes.isEmpty()
			} ?: return null
			val content = contentMethod.invoke(messageType) ?: return null
			val contentClass = content.javaClass
			val filenameMethod = contentClass.methods.firstOrNull {
				it.name == "getFilename" && it.parameterTypes.isEmpty()
			}
			val rawFilename = filenameMethod?.invoke(content) as? String
			val infoMethod = contentClass.methods.firstOrNull {
				it.name == "getInfo" && it.parameterTypes.isEmpty()
			}
			val info = infoMethod?.invoke(content)
			var rawMime: String? = null
			var rawSize: Long? = null
			var durationMillis: Long? = null
			if (info != null) {
				val infoClass = info.javaClass
				val mimeMethod = infoClass.methods.firstOrNull {
					it.name == "getMimetype" && it.parameterTypes.isEmpty()
				}
				rawMime = mimeMethod?.invoke(info) as? String
				val sizeMethod = infoClass.methods.firstOrNull {
					it.name.startsWith("getSize") && it.parameterTypes.isEmpty()
				}
				val sizeObj = sizeMethod?.invoke(info)
				rawSize = sizeObj?.toString()?.toLongOrNull()?.takeIf { it >= 0L }
			}
			if (typeName == "Audio" || typeName == "Video") {
				durationMillis = readDurationMillis(info)
			}
			if (typeName == "Audio" && durationMillis == null) {
				durationMillis = readDurationMillis(
					contentClass.methods.firstOrNull {
						it.name == "getAudio" && it.parameterTypes.isEmpty()
					}?.invoke(content),
				)
			}
			val sourceMethod = contentClass.methods.firstOrNull {
				it.name == "getSource" && it.parameterTypes.isEmpty()
			}
			val source = sourceMethod?.invoke(content)
			var mediaUrl: String? = null
			var mediaJson: String? = null
			if (source != null) {
				val urlMethod = source.javaClass.methods.firstOrNull {
					it.name == "url" && it.parameterTypes.isEmpty()
				}
				mediaUrl = urlMethod?.invoke(source) as? String
				val jsonMethod = source.javaClass.methods.firstOrNull {
					it.name == "toJson" && it.parameterTypes.isEmpty()
				}
				mediaJson = jsonMethod?.invoke(source) as? String
			}
			var thumbUrl: String? = null
			var thumbJson: String? = null
			if (info != null) {
				val thumbSourceMethod = info.javaClass.methods.firstOrNull {
					it.name == "getThumbnailSource" && it.parameterTypes.isEmpty()
				}
				val thumbSource = thumbSourceMethod?.invoke(info)
				if (thumbSource != null) {
					val urlMethod = thumbSource.javaClass.methods.firstOrNull {
						it.name == "url" && it.parameterTypes.isEmpty()
					}
					thumbUrl = urlMethod?.invoke(thumbSource) as? String
					val jsonMethod = thumbSource.javaClass.methods.firstOrNull {
						it.name == "toJson" && it.parameterTypes.isEmpty()
					}
					thumbJson = jsonMethod?.invoke(thumbSource) as? String
				}
			}
			ConnectorAttachmentMetadata(
				fileName = rawFilename,
				mimeType = rawMime,
				size = rawSize,
				uri = mediaUrl,
				mediaSourceJson = mediaJson,
				thumbnailUri = thumbUrl,
				thumbnailSourceJson = thumbJson,
				isAudio = typeName == "Audio",
				durationMillis = durationMillis,
			)
		} catch (e: Exception) {
			null
		}
	}

	/**
	 * Reads a `Duration` reflectively via `getDuration()` / `toMillis()` so the compiled client
	 * carries no direct `java.time.Duration` (Android API 26+) reference on minSdk 21.
	 */
	private fun readDurationMillis(holder: Any?): Long? {
		if (holder == null) return null
		return try {
			val duration = holder.javaClass.methods.firstOrNull {
				it.name == "getDuration" && it.parameterTypes.isEmpty()
			}?.invoke(holder) ?: return null
			val toMillisMethod = duration.javaClass.methods.firstOrNull {
				it.name == "toMillis" && it.parameterTypes.isEmpty()
			} ?: return null
			(toMillisMethod.invoke(duration) as? Long)?.takeIf { it >= 0L }
		} catch (e: Exception) {
			null
		} catch (e: LinkageError) {
			null
		}
	}

	override fun downloadFile(
		attachment: ConnectorAttachmentMetadata,
		destinationDir: File,
		isCancelled: () -> Boolean,
	): DownloadResult {
		val (client, generation) = synchronized(this) {
			val gen = synchronized(lifecycleLock) { activeGeneration }
			Pair(loginClient, gen)
		}
		if (client == null || generation == null) {
			return DownloadResult.Failure(FailureCause.LOGGED_OUT)
		}

		if (isCancelled()) return DownloadResult.Failure(FailureCause.CANCELLED)

		val declaredSize = attachment.size
		if (declaredSize == null ||
			declaredSize <= 0L ||
			declaredSize > ConnectorFileDownloader.MAX_FILE_BYTES
		) {
			return DownloadResult.Failure(FailureCause.OVERSIZE)
		}

		val mediaSourceJson = attachment.mediaSourceJson
		val mediaUrl = attachment.uri
		if (mediaSourceJson.isNullOrBlank() && mediaUrl.isNullOrBlank()) {
			return DownloadResult.Failure(FailureCause.NOT_FOUND)
		}

		val (homeserverUrl, accessToken) = readSessionMediaCredentials(client)
			?: return DownloadResult.Failure(FailureCause.LOGGED_OUT)

		if (!destinationDir.exists()) destinationDir.mkdirs()
		val attachmentsRoot: File = if (destinationDir.name == "matrix_attachments") {
			destinationDir
		} else if (destinationDir.parentFile?.name == "matrix_attachments") {
			destinationDir.parentFile!!
		} else {
			destinationDir
		}
		synchronized(activeDownloadDirs) {
			activeDownloadDirs.add(destinationDir)
		}
		synchronized(activeAttachmentRoots) {
			activeAttachmentRoots.add(attachmentsRoot)
		}
		val store = synchronized(this) { activeStore }
		if (store != null) {
			try {
				val rootsFile = File(store.directory, "matrix_attachment_roots")
				val rootPath = attachmentsRoot.absolutePath
				val existing = if (rootsFile.exists()) rootsFile.readLines() else emptyList()
				if (!existing.contains(rootPath)) {
					rootsFile.appendText(rootPath + "\n")
				}
			} catch (ignored: Exception) {}
		}

		return MatrixBoundedMediaDownloader.download(
			homeserverUrl = homeserverUrl,
			accessToken = accessToken,
			attachment = attachment,
			destinationDir = destinationDir,
			maxBytes = ConnectorFileDownloader.MAX_FILE_BYTES,
			isCurrent = { synchronized(lifecycleLock) { activeGeneration === generation } },
			isCancelled = isCancelled,
			onSessionExpired = { handleSessionExpired() },
			registerAbortHook = { hook ->
				synchronized(activeDownloadAborts) { activeDownloadAborts.add(hook) }
			},
			unregisterAbortHook = { hook ->
				synchronized(activeDownloadAborts) { activeDownloadAborts.remove(hook) }
			},
			cancelWatcher = verificationTimerExecutor,
			ioTimeoutMs = discoveryTimeoutMs,
		)
	}

	private fun readSessionMediaCredentials(client: Any): Pair<String, String>? {
		return try {
			val session = client.javaClass.getMethod("session").invoke(client) ?: return null
			val accessToken = (session.javaClass.getMethod("getAccessToken").invoke(session) as? String)
				?.takeIf { it.isNotBlank() }
				?: return null
			val sessionHomeserver =
				(session.javaClass.getMethod("getHomeserverUrl").invoke(session) as? String)
					?.takeIf { it.isNotBlank() }
			val homeserverUrl = sessionHomeserver
				?: (client.javaClass.getMethod("homeserver").invoke(client) as? String)
					?.takeIf { it.isNotBlank() }
				?: return null
			Pair(homeserverUrl, accessToken)
		} catch (_: Exception) {
			null
		} catch (_: LinkageError) {
			null
		}
	}

	private fun createMediaSource(mediaSourceClass: Class<*>, json: String?, url: String?): Any? {
		val companion = try {
			mediaSourceClass.getField("Companion").get(null)
		} catch (e: Exception) {
			null
		}
		val methods = if (companion != null) companion.javaClass.methods else mediaSourceClass.methods
		val receiver = companion
		if (!json.isNullOrBlank()) {
			val fromJson = methods.firstOrNull {
				it.name == "fromJson" &&
					it.parameterTypes.size == 1 &&
					it.parameterTypes[0] == String::class.java
			}
			if (fromJson != null) {
				try {
					return fromJson.invoke(receiver, json)
				} catch (ignored: Exception) {}
			}
		}
		if (!url.isNullOrBlank()) {
			val fromUrl = methods.firstOrNull {
				it.name == "fromUrl" &&
					it.parameterTypes.size == 1 &&
					it.parameterTypes[0] == String::class.java
			}
			if (fromUrl != null) {
				try {
					return fromUrl.invoke(receiver, url)
				} catch (ignored: Exception) {}
			}
		}
		return null
	}

	@Synchronized
	override fun logout() {
		directChatAttempts.clear()
		val (detached, detachedTyping, detachedVerification) = synchronized(lifecycleLock) {
			activeGeneration = null
			typingLanes.clear()
			val r = detachRoomSubscriptions()
			val t = detachTypingSubscriptions()
			val v = detachVerificationSessions()
			activeStore?.let { sessionFile(it).delete() }
			Triple(r, t, v)
		}
		cancelRoomSubscriptions(detached)
		cancelTypingSubscriptions(detachedTyping)
		cancelVerificationSessions(detachedVerification)
		abortActiveDownloads()
		val downloadDirsToClear = synchronized(activeDownloadDirs) {
			val copy = ArrayList(activeDownloadDirs)
			activeDownloadDirs.clear()
			copy
		}
		for (dir in downloadDirsToClear) {
			try {
				dir.deleteRecursively()
			} catch (ignored: Exception) {}
		}
		val rootsToClear = synchronized(activeAttachmentRoots) {
			val copy = ArrayList(activeAttachmentRoots)
			activeAttachmentRoots.clear()
			copy
		}
		val store = activeStore
		if (store != null) {
			try {
				val rootsFile = File(store.directory, "matrix_attachment_roots")
				if (rootsFile.exists()) {
					rootsFile.readLines().forEach { line ->
						val trimmed = line.trim()
						if (trimmed.isNotEmpty()) rootsToClear.add(File(trimmed))
					}
					rootsFile.delete()
				}
			} catch (ignored: Exception) {}
		}
		for (root in rootsToClear) {
			try {
				root.deleteRecursively()
			} catch (ignored: Exception) {}
		}
		activeStore = null
		val client = loginClient ?: return
		loginClient = null
		try {
			invokeUnit(client, "logout", emptyArray(), emptyArray())
		} catch (e: InterruptedException) {
			Thread.currentThread().interrupt()
		} catch (e: Exception) {
		} catch (e: LinkageError) {
		} finally {
			closeQuietly(client)
		}
	}

	@Synchronized
	override fun close() {
		directChatAttempts.clear()
		val (detached, detachedTyping, detachedVerification) = synchronized(lifecycleLock) {
			activeGeneration = null
			typingLanes.clear()
			Triple(detachRoomSubscriptions(), detachTypingSubscriptions(), detachVerificationSessions())
		}
		cancelRoomSubscriptions(detached)
		cancelTypingSubscriptions(detachedTyping)
		cancelVerificationSessions(detachedVerification)
		abortActiveDownloads()
		val downloadDirsToClear = synchronized(activeDownloadDirs) {
			val copy = ArrayList(activeDownloadDirs)
			activeDownloadDirs.clear()
			copy
		}
		for (dir in downloadDirsToClear) {
			try {
				dir.deleteRecursively()
			} catch (ignored: Exception) {}
		}
		val rootsToClear = synchronized(activeAttachmentRoots) {
			val copy = ArrayList(activeAttachmentRoots)
			activeAttachmentRoots.clear()
			copy
		}
		val store = activeStore
		if (store != null) {
			try {
				val rootsFile = File(store.directory, "matrix_attachment_roots")
				if (rootsFile.exists()) {
					rootsFile.readLines().forEach { line ->
						val trimmed = line.trim()
						if (trimmed.isNotEmpty()) rootsToClear.add(File(trimmed))
					}
					rootsFile.delete()
				}
			} catch (ignored: Exception) {}
		}
		for (root in rootsToClear) {
			try {
				root.deleteRecursively()
			} catch (ignored: Exception) {}
		}
		val client = loginClient
		loginClient = null
		activeStore = null
		closeQuietly(client)
	}

	/**
	 * Bridges `ClientBuilder.build(Continuation<? super Client>): Object`'s suspend
	 * bytecode signature to a blocking call. `build()` may complete synchronously
	 * (no real suspension point hit; the invoked method returns the [Any] result
	 * directly) or asynchronously (the invoked method returns [COROUTINE_SUSPENDED]
	 * and later calls [Continuation.resumeWith] from another thread), so both paths
	 * are handled explicitly rather than assumed.
	 *
	 * A build that completes after [discoveryTimeoutMs] races the timing-out
	 * caller: [claimed] arbitrates which side owns the result so exactly one of
	 * them either uses it or closes it, never both and never neither.
	 */
	private fun buildClient(builder: Any, builderClass: Class<*>): Any {
		val buildMethod = builderClass.getMethod("build", Continuation::class.java)
		val outcome = AtomicReference<Result<Any?>>()
		val latch = CountDownLatch(1)
		val claimed = AtomicBoolean(false)
		// MX-071a: ClientBuilder.build() never completes under an EmptyCoroutineContext
		// (nor a Job-only one) on SDK 26.08.05; with a dispatcher it finishes in well
		// under a second, as it does for a structured caller.
		val job = newCoroutineJob()
		val continuation = object : Continuation<Any?> {
			override val context: CoroutineContext = sdkCallContext(job)
			override fun resumeWith(result: Result<Any?>) {
				outcome.set(result)
				latch.countDown()
				// If the caller already timed out and claimed abandonment, this
				// delivery has no owner left to close its client; do it here.
				if (!claimed.compareAndSet(false, true)) closeQuietly(result.getOrNull())
			}
		}
		val invokeResult = buildMethod.invoke(builder, continuation)
		if (invokeResult !== COROUTINE_SUSPENDED) return invokeResult ?: throw DiscoveryAdapterFailure()
		val completedInTime = try {
			latch.await(discoveryTimeoutMs, TimeUnit.MILLISECONDS)
		} catch (e: InterruptedException) {
			// Abandoning on interrupt is the same race as abandoning on timeout: if
			// resumeWith already delivered, we own its client and must close it
			// before rethrowing; otherwise any later delivery closes itself.
			if (!claimed.compareAndSet(false, true)) closeQuietly(outcome.get()?.getOrNull())
			throw e
		}
		if (!completedInTime && claimed.compareAndSet(false, true)) {
			// Won the race to claim abandonment before resumeWith could: no result
			// is available yet, and any later delivery closes itself.
			cancelCoroutineJob(job)
			throw DiscoveryAdapterFailure()
		}
		// Either the latch reached zero before timing out, or resumeWith claimed
		// the result concurrently with our timeout check; either way it is safe
		// to consume the outcome now.
		return (outcome.get() ?: throw DiscoveryAdapterFailure()).getOrThrow()
			?: throw DiscoveryAdapterFailure()
	}

	/** Creates a `kotlinx.coroutines.Job` reflectively, or null if unavailable. */
	private fun newCoroutineJob(): Any? = try {
		val jobKt = Class.forName("kotlinx.coroutines.JobKt")
		jobKt.getMethod("Job", Class.forName("kotlinx.coroutines.Job")).invoke(null, null)
	} catch (e: Exception) {
		null
	}

	/** [job] plus `Dispatchers.Default` when available; the SDK needs a dispatcher to complete. */
	private fun sdkCallContext(job: Any?): CoroutineContext {
		var context: CoroutineContext = job as? CoroutineContext ?: EmptyCoroutineContext
		try {
			val dispatchers = Class.forName("kotlinx.coroutines.Dispatchers")
			val default = dispatchers.getMethod(
				"getDefault",
			).invoke(dispatchers.getField("INSTANCE").get(null))
			if (default is CoroutineContext) context += default
		} catch (e: Exception) {
			// Fall back to the job alone.
		}
		return context
	}

	private fun cancelCoroutineJob(job: Any?) {
		if (job == null) return
		try {
			job.javaClass.methods.firstOrNull {
				it.name == "cancel" &&
					it.parameterTypes.size == 1 &&
					CancellationException::class.java.isAssignableFrom(it.parameterTypes[0])
			}?.invoke(job, CancellationException("Matrix client build finished"))
		} catch (ignored: Exception) {}
	}

	private fun mapThrowable(throwable: Throwable): RecoverableErrorDetail =
		MatrixHomeserverDiscoveryFailureMapper.mapClientBuildExceptionClassName(
			throwable.javaClass.simpleName,
		)

	private fun mapLoginFailure(throwable: Throwable): RecoverableErrorDetail {
		if (throwable.javaClass.simpleName != "MatrixApi") return LOGIN_FAILED
		return try {
			val kind = throwable.javaClass.getMethod("getKind").invoke(throwable)
			if (kind.javaClass.simpleName == "LimitExceeded") {
				RecoverableErrorDetail.RATE_LIMITED
			} else if (kind.javaClass.simpleName in setOf("Forbidden", "Unauthorized")) {
				INVALID_CREDENTIALS
			} else {
				LOGIN_FAILED
			}
		} catch (e: ReflectiveOperationException) {
			LOGIN_FAILED
		}
	}

	private fun retryAfterMs(throwable: Throwable, detail: RecoverableErrorDetail): Long? {
		if (detail != RecoverableErrorDetail.RATE_LIMITED) return null
		return try {
			val kind = throwable.javaClass.getMethod("getKind").invoke(throwable)
			val value = kind.javaClass.getMethod("getRetryAfterMs-6VbMDqA").invoke(kind)
			val delay = when (value) {
				is ULong -> if (value <= Long.MAX_VALUE.toULong()) value.toLong() else null
				is Number -> value.toLong()
				else -> null
			}
			delay?.takeIf { it > 0 }
		} catch (_: ReflectiveOperationException) {
			null
		}
	}

	private fun invokeUnit(
		target: Any,
		methodName: String,
		parameterTypes: Array<Class<*>>,
		arguments: Array<Any?>,
	) {
		invokeValue(target, methodName, parameterTypes, arguments)
	}

	private fun invokeValue(
		target: Any,
		methodName: String,
		parameterTypes: Array<Class<*>>,
		arguments: Array<Any?>,
	): Any? {
		val method = target.javaClass.getMethod(
			methodName,
			*(parameterTypes + Continuation::class.java),
		)
		val outcome = AtomicReference<Result<Any?>>()
		val latch = CountDownLatch(1)
		val job = newCoroutineJob()
		val continuation = object : Continuation<Any?> {
			override val context: CoroutineContext = sdkCallContext(job)
			override fun resumeWith(result: Result<Any?>) {
				outcome.set(result)
				latch.countDown()
			}
		}
		val invokeResult = method.invoke(target, *(arguments + continuation))
		if (invokeResult !== COROUTINE_SUSPENDED) return invokeResult
		if (!latch.await(discoveryTimeoutMs, TimeUnit.MILLISECONDS)) {
			cancelCoroutineJob(job)
			throw DiscoveryAdapterFailure()
		}
		return (outcome.get() ?: throw DiscoveryAdapterFailure()).getOrThrow()
	}

	/**
	 * Bridges a suspend SDK call that returns an owned closeable value. If delivery loses a race
	 * with timeout or interruption, [abandon] disposes the late value on the delivery thread.
	 */
	private fun invokeCloseableValue(
		target: Any,
		methodName: String,
		parameterTypes: Array<Class<*>>,
		arguments: Array<Any?>,
		abandon: (Any?) -> Unit,
	): Any {
		val method = target.javaClass.getMethod(
			methodName,
			*(parameterTypes + Continuation::class.java),
		)
		val outcome = AtomicReference<Result<Any?>>()
		val latch = CountDownLatch(1)
		val claimed = AtomicBoolean(false)
		val continuation = object : Continuation<Any?> {
			override val context: CoroutineContext = EmptyCoroutineContext
			override fun resumeWith(result: Result<Any?>) {
				outcome.set(result)
				latch.countDown()
				if (!claimed.compareAndSet(false, true)) abandon(result.getOrNull())
			}
		}
		val invokeResult = method.invoke(target, *(arguments + continuation))
		if (invokeResult !== COROUTINE_SUSPENDED) {
			return invokeResult ?: throw SnapshotAdapterFailure()
		}
		val completedInTime = try {
			latch.await(discoveryTimeoutMs, TimeUnit.MILLISECONDS)
		} catch (e: InterruptedException) {
			if (!claimed.compareAndSet(false, true)) abandon(outcome.get()?.getOrNull())
			throw e
		}
		if (!completedInTime && claimed.compareAndSet(false, true)) {
			throw SnapshotAdapterFailure()
		}
		return (outcome.get() ?: throw SnapshotAdapterFailure()).getOrThrow()
			?: throw SnapshotAdapterFailure()
	}

	private fun readHomeserverUrl(client: Any): String =
		(client.javaClass.getMethod("homeserver").invoke(client) as? String)
			?.takeIf { it.isNotEmpty() }
			?: throw DiscoveryAdapterFailure()

	private fun track(builders: MutableList<Any>, candidate: Any): Any {
		if (builders.none { it === candidate }) builders.add(candidate)
		return candidate
	}

	private fun closeQuietly(target: Any?) {
		if (target == null) return
		try {
			target.javaClass.getMethod("close").invoke(target)
		} catch (e: ReflectiveOperationException) {
		} catch (e: LinkageError) {
		}
	}

	private fun cancelAndCloseQuietly(target: Any?) {
		if (target == null) return
		try {
			target.javaClass.getMethod("cancel").invoke(target)
		} catch (e: ReflectiveOperationException) {
		} catch (e: LinkageError) {
		} finally {
			closeQuietly(target)
		}
	}

	private fun destroyQuietly(target: Any?) {
		if (target == null) return
		try {
			target.javaClass.getMethod("destroy").invoke(target)
		} catch (e: ReflectiveOperationException) {
		} catch (e: LinkageError) {
		}
	}

	/** Adapter-side failure (timeout, missing/blank result) with no SDK exception to map. */
	private class DiscoveryAdapterFailure : Exception()
	private class SnapshotAdapterFailure : Exception()

	/**
	 * [claimStore] found its directory already in [openedStores]. Kept distinct from a
	 * generic [IOException] so [restore] can report it as a recoverable [LOGIN_FAILED]
	 * failure instead of folding it into the same catch clause that maps a genuinely
	 * missing or unreadable sidecar to [MatrixLoginClient.RestoreResult.NotFound].
	 */
	private class StoreAlreadyClaimedException :
		IOException("Matrix store already opened in this process")

	private companion object {
		private const val MAX_POLL_ANSWERS = 20
		val ATTACHMENT_TYPE_NAMES = setOf("File", "Image", "Video", "Audio")
		val EXPIRED_TOKEN_NAMES = setOf("UnknownToken", "MissingToken")
		val EXPIRED_TOKEN_CODES = setOf("M_UNKNOWN_TOKEN", "M_MISSING_TOKEN")
		val INVITE_ID_REGEX = Regex("@[^\\s:\\p{Cntrl}\\p{Cf}\\uFFFD]+:[^\\s\\p{Cntrl}\\p{Cf}\\uFFFD]+")
		val OFFLINE_ERROR_REGEX =
			Regex("offline|network|connection|timed? ?out|dns|unreachable|error sending request")
		val openedStores = HashSet<String>()
		const val CLIENT_BUILDER_CLASS_NAME = "org.matrix.rustcomponents.sdk.ClientBuilder"
		const val SQLITE_STORE_BUILDER_CLASS_NAME = "org.matrix.rustcomponents.sdk.SqliteStoreBuilder"
		const val SESSION_CLASS_NAME = "org.matrix.rustcomponents.sdk.Session"
		const val SESSION_DELEGATE_CLASS_NAME = "org.matrix.rustcomponents.sdk.ClientSessionDelegate"
		const val SESSION_DELEGATE_FACTORY_CLASS_NAME =
			"org.briarproject.briar.matrix.DirectMatrixClientSessionDelegateFactory"
		const val TIMELINE_LISTENER_CLASS_NAME = "org.matrix.rustcomponents.sdk.TimelineListener"
		const val DIRECTORY_LISTENER_CLASS_NAME =
			"org.matrix.rustcomponents.sdk.RoomDirectorySearchEntriesListener"
		const val CREATE_ROOM_PARAMETERS_CLASS_NAME =
			"org.matrix.rustcomponents.sdk.CreateRoomParameters"
		const val ROOM_VISIBILITY_CLASS_NAME =
			"org.matrix.rustcomponents.sdk.RoomVisibility"
		const val ROOM_VISIBILITY_PRIVATE_CLASS_NAME =
			"org.matrix.rustcomponents.sdk.RoomVisibility\$Private"
		const val ROOM_PRESET_CLASS_NAME =
			"org.matrix.rustcomponents.sdk.RoomPreset"
		const val TYPING_NOTIFICATIONS_LISTENER_CLASS_NAME =
			"org.matrix.rustcomponents.sdk.TypingNotificationsListener"
		const val FORMATTED_BODY_CLASS_NAME = "org.matrix.rustcomponents.sdk.FormattedBody"
		const val TEXT_MESSAGE_CONTENT_CLASS_NAME = "org.matrix.rustcomponents.sdk.TextMessageContent"
		const val MESSAGE_TYPE_CLASS_NAME = "org.matrix.rustcomponents.sdk.MessageType"
		const val MESSAGE_TYPE_TEXT_CLASS_NAME = "org.matrix.rustcomponents.sdk.MessageType\$Text"
		const val EMOTE_MESSAGE_CONTENT_CLASS_NAME =
			"org.matrix.rustcomponents.sdk.EmoteMessageContent"
		const val MESSAGE_TYPE_EMOTE_CLASS_NAME = "org.matrix.rustcomponents.sdk.MessageType\$Emote"
		const val ROOM_MESSAGE_EVENT_CONTENT_CLASS_NAME =
			"org.matrix.rustcomponents.sdk.RoomMessageEventContentWithoutRelation"
		const val UPLOAD_SOURCE_CLASS_NAME = "org.matrix.rustcomponents.sdk.UploadSource"
		const val UPLOAD_SOURCE_DATA_CLASS_NAME = "org.matrix.rustcomponents.sdk.UploadSource\$Data"
		const val UPLOAD_PARAMETERS_CLASS_NAME = "org.matrix.rustcomponents.sdk.UploadParameters"
		const val MENTIONS_CLASS_NAME = "org.matrix.rustcomponents.sdk.Mentions"
		const val IMAGE_INFO_CLASS_NAME = "org.matrix.rustcomponents.sdk.ImageInfo"
		const val THUMBNAIL_INFO_CLASS_NAME = "org.matrix.rustcomponents.sdk.ThumbnailInfo"
		const val EVENT_OR_TRANSACTION_ID_CLASS_NAME =
			"org.matrix.rustcomponents.sdk.EventOrTransactionId"
		const val EVENT_ID_CLASS_NAME = "org.matrix.rustcomponents.sdk.EventOrTransactionId\$EventId"
		const val EDITED_CONTENT_CLASS_NAME = "org.matrix.rustcomponents.sdk.EditedContent"
		const val EDITED_CONTENT_ROOM_MESSAGE_CLASS_NAME =
			"org.matrix.rustcomponents.sdk.EditedContent\$RoomMessage"
		const val MEDIA_SOURCE_CLASS_NAME = "org.matrix.rustcomponents.sdk.MediaSource"
		const val RECEIPT_TYPE_CLASS_NAME = "org.matrix.rustcomponents.sdk.ReceiptType"
		const val ULONG_CLASS_NAME = "kotlin.ULong"
		const val DEFAULT_CONSTRUCTOR_MARKER_CLASS_NAME = "kotlin.jvm.internal.DefaultConstructorMarker"
		const val PAGINATE_BACKWARDS_METHOD_NAME = "paginateBackwards-vckuEUM"
		const val MEMBERS_NEXT_CHUNK_METHOD_NAME = "nextChunk-WZ4Q5Ns"
		const val MAX_ROOM_MEMBERS_PAGE_SIZE = 100
		const val TIMESTAMP_GETTER_NAME = "getTimestamp-s-VKNKU"
		const val MAX_UNSIGNED_SHORT = 0xFFFF
		const val MAX_OLDER_PAGINATION_STEPS = 10
		const val DEVICE_NAME = "Harbor"
		const val AEAD_TRANSFORMATION = "AES/GCM/NoPadding"
		const val GCM_NONCE_LENGTH_BYTES = 12
		const val GCM_TAG_LENGTH_BITS = 128
	}
}

internal fun sanitizeAttachmentFileName(rawName: String?): String {
	if (rawName.isNullOrBlank()) {
		return "attachment_" + UUID.randomUUID().toString()
	}
	val baseName = rawName.substringAfterLast('/').substringAfterLast('\\').trim()
	val stripped = baseName.trimStart('.')
	val safeChars = stripped.filter {
		it != '/' && it != '\\' && it != '\u0000' && it != '\r' && it != '\n'
	}.trim()
	if (safeChars.isEmpty() || safeChars == "." || safeChars == "..") {
		return "attachment_" + UUID.randomUUID().toString()
	}
	val capped = if (safeChars.length > 128) {
		val ext = safeChars.substringAfterLast('.', "")
		if (ext.isNotEmpty() && ext.length < 16) {
			safeChars.take(128 - ext.length - 1) + "." + ext
		} else {
			safeChars.take(128)
		}
	} else {
		safeChars
	}
	return capped.ifEmpty { "attachment_" + UUID.randomUUID().toString() }
}
