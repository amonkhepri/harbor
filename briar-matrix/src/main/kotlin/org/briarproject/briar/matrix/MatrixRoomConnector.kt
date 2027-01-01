package org.briarproject.briar.matrix

import org.briarproject.briar.api.connector.ConnectorRoomInviter
import org.briarproject.briar.api.connector.ConnectorRoomInviter.InviteResult
import org.briarproject.briar.api.connector.ConnectorRoomMemberBanner
import org.briarproject.briar.api.connector.ConnectorRoomMemberRemover
import org.briarproject.briar.api.connector.ConnectorRoomMemberRemover.RemoveResult
import org.briarproject.briar.api.connector.ConnectorPinnedMessages
import org.briarproject.briar.api.connector.ConnectorRoomMembers
import org.briarproject.briar.api.connector.ConnectorRoomSuccessor
import org.briarproject.briar.api.connector.ConnectorRoomFavouriter
import org.briarproject.briar.api.connector.ConnectorRoomDirectory
import org.briarproject.briar.api.connector.ConnectorUserIgnorer
import org.briarproject.briar.api.connector.ConnectorUserIgnorer.IgnoreResult
import org.briarproject.briar.api.connector.ConnectorRoomNotifications.PreparedNotifications
import org.briarproject.bramble.api.system.Clock
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorDirectChatStarter.PreparedDirectChat
import org.briarproject.briar.api.connector.ConnectorFileSender
import java.io.File
import org.briarproject.briar.api.connector.ConnectorImageSender
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageDeleter
import org.briarproject.briar.api.connector.ConnectorMessageEditor
import org.briarproject.briar.api.connector.ConnectorMessageReporter
import org.briarproject.briar.api.connector.ConnectorMessageReporter.ReportResult
import org.briarproject.briar.api.connector.ConnectorReactionRemover
import org.briarproject.briar.api.connector.ConnectorReactionSender
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.LoadFailed
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.SessionExpired
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorMediaKind
import org.briarproject.briar.api.connector.ConnectorOlderMessageLoader
import org.briarproject.briar.api.connector.ConnectorOlderMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorNavigationContext
import org.briarproject.briar.api.connector.ConnectorReadMarker
import org.briarproject.briar.api.connector.ConnectorReconnectAction
import org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner
import org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter
import org.briarproject.briar.api.connector.ConnectorRoomLeaver
import org.briarproject.briar.api.connector.ConnectorRoomObserver
import org.briarproject.briar.api.connector.ConnectorRoomRenamer
import org.briarproject.briar.api.connector.ConnectorRoomTopicEditor
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorReplySender
import org.briarproject.briar.api.connector.ConnectorEmoteSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ConnectorThumbnailLoader
import org.briarproject.briar.api.connector.ConnectorUnreadMarker
import org.briarproject.briar.api.connector.ConnectorTypingSender
import org.briarproject.briar.api.connector.ConnectorTypingObserver
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.api.matrix.MatrixConnector

/**
 * Enabled Matrix [MatrixConnector] (MX-006A): maps joined, non-space rooms
 * from [roomSnapshotClient]'s retained/restored SDK client to
 * connector-neutral [ConnectorThread] rows. Authorization mirrors
 * [authSession]'s [MatrixAuthState.READY] state, the only state in which a
 * usable client is retained. [messageSnapshotClient] reads recent messages
 * for one room (MX-007 sub-slice 4): a `null` result (no session, room not
 * found, or timeline load failure) maps to [ConnectorMessageReadResult
 * .LoadFailed], and a list — including an empty one — maps to
 * [ConnectorMessageReadResult.Success]. [getRecentThreads] wires each row's
 * latest-message preview from the same [messageSnapshotClient] (MX-007 M3
 * item 3 follow-up): a load failure or empty result leaves the row at its
 * prior no-known-latest-message defaults, so one room's message-read failure
 * cannot drop the room from the inbox or crash listing. [getRecentThreads]
 * also bounds its whole per-room preview loop to [recentThreadsBudgetMs]
 * (MX-034): once that wall-clock budget is spent, remaining rooms in the same
 * call skip their [messageSnapshotClient] round trip and fall back to the
 * same no-known-latest-message defaults, so one slow or stalled room cannot
 * hold up every other room's preview. [messageSendClient]
 * backs the opt-in [ConnectorTextSender] capability (MX-013), the opt-in [ConnectorImageSender]
 * capability (MX-014), and the opt-in [ConnectorReadMarker] capability (MX-019): all three write
 * capabilities fail closed, the same as reading, when not authorized.
 */
class MatrixRoomConnector @JvmOverloads constructor(
	private val roomSnapshotClient: MatrixRoomSnapshotClient,
	private val authSession: MatrixAuthSession,
	private val messageSnapshotClient: MatrixMessageSnapshotClient,
	private val messageSendClient: MatrixMessageSendClient,
	private val clock: Clock,
	private val recentThreadsBudgetMs: Long = DEFAULT_RECENT_THREADS_BUDGET_MS,
	private val fileDownloadClient: MatrixFileDownloadClient? = null,
	private val maxInvitations: Int = DEFAULT_INVITATION_LIMIT,
) : MatrixConnector,
	ConnectorRoomMembers,
	ConnectorPinnedMessages,
	ConnectorRoomSuccessor,
	ConnectorRoomDirectory,
	ConnectorRoomMemberRemover,
	ConnectorRoomMemberBanner,
	ConnectorRoomInviter,
	ConnectorRoomRenamer,
	ConnectorRoomTopicEditor,
	ConnectorMessageReporter,
	ConnectorUserIgnorer,
	org.briarproject.briar.api.connector.ConnectorRoomNotifications,
	ConnectorEmoteSender,
	ConnectorReplySender,
	ConnectorImageSender,
	ConnectorFileSender,
	ConnectorFileDownloader,
	ConnectorReadMarker,
	ConnectorUnreadMarker,
	ConnectorRoomFavouriter,
	ConnectorRoomLeaver,
	ConnectorRoomInvitationAccepter,
	ConnectorRoomInvitationDecliner,
	org.briarproject.briar.api.connector.ConnectorDirectChatStarter,
	ConnectorTypingSender,
	ConnectorMessageDeleter,
	ConnectorMessageEditor,
	ConnectorReactionSender,
	ConnectorReactionRemover,
	org.briarproject.briar.api.connector.ConnectorPollResponder,
	ConnectorRoomObserver,
	ConnectorTypingObserver,
	ConnectorThumbnailLoader,
	ConnectorOlderMessageLoader,
	ConnectorReconnectAction,
	org.briarproject.briar.api.connector.ConnectorDecryptionRetry {
	override fun retryDecryption(threadId: String, sessionId: String): Boolean =
		isAuthorized() && messageSnapshotClient.retryDecryption(threadId, sessionId)

	override val source: ConnectorSource = ConnectorSources.MATRIX

	override fun isEnabled(): Boolean = true

	override fun isSessionExpired(): Boolean = authSession.getSnapshot().errorDetail == SESSION_EXPIRED

	override fun isAuthorized(): Boolean =
		!isSessionExpired() && authSession.getSnapshot().authState == MatrixAuthState.READY

	override fun prepareReconnect(
		navigationContext: ConnectorNavigationContext?,
	): ConnectorReconnectAction.PreparedReconnect? {
		if (!isEnabled() || !isSessionExpired()) return null
		return object : ConnectorReconnectAction.PreparedReconnect {
			override val navigationContext: ConnectorNavigationContext? = navigationContext
			override fun isCurrent(): Boolean = isSessionExpired()
			override fun reconnect(): Boolean = isCurrent()
		}
	}

	override fun prepareRoomMembers(threadId: String): ConnectorRoomMembers.PreparedMembers? {
		if (!isAuthorized()) return null
		val prepared = roomSnapshotClient.prepareRoomMembers(threadId) ?: return null
		return object : ConnectorRoomMembers.PreparedMembers {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun loadMembers(limit: Int) =
				if (isCurrent()) prepared.loadMembers(limit)?.takeIf { isCurrent() } else null
		}
	}

	override fun preparePinnedMessages(threadId: String): ConnectorPinnedMessages.PreparedPinned? {
		val reader = roomSnapshotClient.takeIf { isAuthorized() } as? ConnectorPinnedMessages
		val prepared = reader?.preparePinnedMessages(threadId) ?: return null
		return object : ConnectorPinnedMessages.PreparedPinned {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun pinnedMessageIds() =
				prepared.takeIf { isCurrent() }?.pinnedMessageIds()?.takeIf { isCurrent() }
			override fun pinState() = prepared.takeIf { isCurrent() }?.pinState()?.takeIf { isCurrent() }
			override fun setPinned(messageId: String, pinned: Boolean) = if (isCurrent()) {
				prepared.setPinned(messageId, pinned)
			} else {
				ConnectorPinnedMessages.PinResult.SESSION_LOST
			}
		}
	}

	override fun prepareRoomSuccessor(threadId: String): ConnectorRoomSuccessor.PreparedSuccessor? {
		val reader = roomSnapshotClient.takeIf { isAuthorized() } as? ConnectorRoomSuccessor
		val prepared = reader?.prepareRoomSuccessor(threadId) ?: return null
		return object : ConnectorRoomSuccessor.PreparedSuccessor {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun successor() = prepared.takeIf { isCurrent() }?.successor()?.takeIf { isCurrent() }
		}
	}

	override fun prepareDirectorySearch(): ConnectorRoomDirectory.PreparedSearch? {
		val directory = roomSnapshotClient.takeIf { isAuthorized() } as? ConnectorRoomDirectory
		val prepared = directory?.prepareDirectorySearch() ?: return null
		return object : ConnectorRoomDirectory.PreparedSearch {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun search(query: String, limit: Int) =
				prepared.takeIf { isCurrent() }?.search(query, limit)?.takeIf { isCurrent() }
		}
	}

	override fun prepareMemberRemoval(threadId: String): ConnectorRoomMemberRemover.PreparedRemoval? {
		val remover = roomSnapshotClient.takeIf { isAuthorized() } as? ConnectorRoomMemberRemover
		val prepared = remover?.prepareMemberRemoval(threadId) ?: return null
		return object : ConnectorRoomMemberRemover.PreparedRemoval {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun canRemove() = isCurrent() && prepared.canRemove()
			override fun remove(userId: String) =
				prepared.takeIf { isCurrent() }?.remove(userId)?.takeIf { isCurrent() }
					?: RemoveResult.SESSION_LOST
		}
	}

	override fun prepareMemberBan(threadId: String): ConnectorRoomMemberBanner.PreparedBan? {
		val banner = roomSnapshotClient.takeIf { isAuthorized() } as? ConnectorRoomMemberBanner
		val prepared = banner?.prepareMemberBan(threadId) ?: return null
		return object : ConnectorRoomMemberBanner.PreparedBan {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun canBan() = isCurrent() && prepared.canBan()
			override fun ban(userId: String) =
				prepared.takeIf { isCurrent() }?.ban(userId)?.takeIf { isCurrent() }
					?: RemoveResult.SESSION_LOST
		}
	}

	override fun prepareRoomInvite(threadId: String): ConnectorRoomInviter.PreparedInvite? {
		if (!isAuthorized()) return null
		val inviter = (roomSnapshotClient as? ConnectorRoomInviter)
			?: (messageSendClient as? ConnectorRoomInviter) ?: return null
		val prepared = inviter.prepareRoomInvite(threadId) ?: return null
		return object : ConnectorRoomInviter.PreparedInvite {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun invite(userId: String) =
				prepared.takeIf { isCurrent() }?.invite(userId)?.takeIf { isCurrent() }
					?: InviteResult.SESSION_LOST
		}
	}

	override fun prepareRoomRename(threadId: String): ConnectorRoomRenamer.PreparedRename? {
		if (!isAuthorized()) return null
		val renamer = roomSnapshotClient as? ConnectorRoomRenamer ?: return null
		val prepared = renamer.prepareRoomRename(threadId) ?: return null
		return object : ConnectorRoomRenamer.PreparedRename {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun currentName() = if (isCurrent()) prepared.currentName() else null
			override fun rename(name: String) =
				prepared.takeIf { isCurrent() }?.rename(name)?.takeIf { isCurrent() }
					?: ConnectorRoomRenamer.RenameResult.SESSION_LOST
		}
	}

	override fun prepareTopicEdit(threadId: String): ConnectorRoomTopicEditor.PreparedTopicEdit? {
		val editor = roomSnapshotClient.takeIf { isAuthorized() } as? ConnectorRoomTopicEditor
		val prepared = editor?.prepareTopicEdit(threadId) ?: return null
		return object : ConnectorRoomTopicEditor.PreparedTopicEdit {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun currentTopic() = if (isCurrent()) prepared.currentTopic() else null
			override fun setTopic(topic: String) =
				prepared.takeIf { isCurrent() }?.setTopic(topic)?.takeIf { isCurrent() }
					?: ConnectorRoomRenamer.RenameResult.SESSION_LOST
		}
	}

	override fun prepareReport(threadId: String): ConnectorMessageReporter.PreparedReport? {
		if (!isAuthorized()) return null
		val reporter = (roomSnapshotClient as? ConnectorMessageReporter)
			?: (messageSendClient as? ConnectorMessageReporter) ?: return null
		val prepared = reporter.prepareReport(threadId) ?: return null
		return object : ConnectorMessageReporter.PreparedReport {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun report(messageId: String, reason: String?) =
				prepared.takeIf { isCurrent() }?.report(messageId, reason)?.takeIf { isCurrent() }
					?: ReportResult.SESSION_LOST
		}
	}

	override fun confirmedIgnored() = (roomSnapshotClient as? ConnectorUserIgnorer)
		.let { if (it == null) emptySet() else it.confirmedIgnored() }

	override fun observeIgnored(listener: () -> Unit) =
		(roomSnapshotClient as? ConnectorUserIgnorer)?.observeIgnored(listener) ?: AutoCloseable {}

	override fun prepareUserIgnore(): ConnectorUserIgnorer.PreparedUserIgnore? {
		if (!isAuthorized()) return null
		val prepared = (roomSnapshotClient as? ConnectorUserIgnorer)?.prepareUserIgnore() ?: return null
		return object : ConnectorUserIgnorer.PreparedUserIgnore {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			private fun call(fn: () -> IgnoreResult) =
				prepared.takeIf { isCurrent() }?.let { fn() }?.takeIf { isCurrent() }
					?: IgnoreResult.SESSION_LOST
			override fun ignoredUsers() =
				prepared.takeIf { isCurrent() }?.ignoredUsers()?.takeIf { isCurrent() }
			override fun ignoreUser(userId: String) = call { prepared.ignoreUser(userId) }
			override fun unignoreUser(userId: String) = call { prepared.unignoreUser(userId) }
		}
	}

	override fun prepareRoomNotifications(threadId: String): PreparedNotifications? {
		if (!isAuthorized()) return null
		val prepared = roomSnapshotClient.prepareRoomNotifications(threadId) ?: return null
		return object : PreparedNotifications {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun readMuted() = if (isCurrent()) prepared.readMuted() else null
			override fun setMuted(muted: Boolean) = if (isCurrent()) prepared.setMuted(muted) else null
		}
	}

	override fun getThreadTopic(threadId: String): String? = if (isAuthorized()) {
		roomSnapshotClient.getRoomTopic(threadId)
	} else {
		null
	}

	override fun getThreadCanonicalAlias(threadId: String): String? = if (isAuthorized()) {
		roomSnapshotClient.getRoomCanonicalAlias(threadId)
	} else {
		null
	}

	override fun getThreadUnreadCount(threadId: String): Int? = if (isAuthorized()) {
		roomSnapshotClient.getRoomUnreadCount(threadId)
	} else {
		null
	}

	override fun getThreadMemberCount(threadId: String): Int? = if (isAuthorized()) {
		roomSnapshotClient.getRoomMemberCount(threadId)
	} else {
		null
	}

	override fun getThreadEncryption(threadId: String): Boolean? = if (isAuthorized()) {
		roomSnapshotClient.getRoomEncryption(threadId)
	} else {
		null
	}

	override fun getRecentThreads(limit: Int): List<ConnectorThread> {
		if (!isAuthorized()) return emptyList()

		// Refreshes are disabled: MatrixConnector.SUPPORTS_BOUNDED_REFRESH is false.
		// No bounded SDK refresh exists using the verified sdk-android 26.08.05 call sequence.
		// Stopping here for scope splitting instead of inventing Fake/V2 Sync APIs.
		val deadlineMs = clock.currentTimeMillis() + recentThreadsBudgetMs
		val joinedSnapshots = roomSnapshotClient.getJoinedRooms(limit)
		val invitationLimit = minOf(limit.coerceAtLeast(0), maxInvitations)
		val invitedSnapshots = if (invitationLimit > 0) {
			roomSnapshotClient.getInvitedRooms(invitationLimit).take(invitationLimit)
		} else {
			emptyList()
		}

		// Previews obey the ignore list. While it has never been read, none is shown.
		prepareUserIgnore()?.ignoredUsers()
		val ignored = confirmedIgnored()
		val joinedThreads = joinedSnapshots.map { snapshot ->
			val latest = if (ignored != null && clock.currentTimeMillis() < deadlineMs) {
				val window = if (ignored.isEmpty()) 1 else IGNORED_PREVIEW_WINDOW
				messageSnapshotClient.getRecentMessages(snapshot.roomId, window)?.lastOrNull {
					if (!it.type.isMessage) return@lastOrNull false
					val id = it.senderId.trim()
					val server = id.substringAfter(':', "")
					id.removeSuffix(server) + server.lowercase(java.util.Locale.ROOT) !in ignored
				}
			} else {
				null
			}
			ConnectorThread(
				source = source,
				threadId = snapshot.roomId,
				title = snapshot.displayName,
				latestActivityDateSeconds = latest?.originServerTimestampSeconds
					?.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
					?.toInt() ?: 0,
				latestMessageText = latest?.bodyText ?: "",
				isLatestMessageOutgoing = latest?.isOutgoing ?: false,
				latestMessageType = latest?.type ?: ConnectorMessageType.TEXT,
				latestMediaKind = latest?.let(::mediaKind),
				latestSenderLabel = latest?.takeIf { !it.isOutgoing }?.let(::senderLabel),
				unreadCount = snapshot.unreadCount,
				isMarkedUnread = snapshot.isMarkedUnread,
				topic = snapshot.topic,
				isInvited = false,
				isDirect = snapshot.isDirect,
				isEncrypted = snapshot.isEncrypted,
				memberCount = snapshot.memberCount,
				canonicalAlias = snapshot.canonicalAlias,
				isFavourite = snapshot.isFavourite,
				unreadMentionCount = snapshot.unreadMentionCount,
			)
		}

		val invitedThreads = invitedSnapshots.map { snapshot ->
			ConnectorThread(
				source = source,
				threadId = snapshot.roomId,
				title = snapshot.displayName,
				latestActivityDateSeconds = 0,
				latestMessageText = snapshot.topic ?: "",
				isLatestMessageOutgoing = false,
				latestMessageType = ConnectorMessageType.TEXT,
				unreadCount = null,
				isMarkedUnread = null,
				topic = snapshot.topic,
				isInvited = true,
				isDirect = snapshot.isDirect,
				isEncrypted = snapshot.isEncrypted,
				memberCount = snapshot.memberCount,
				canonicalAlias = snapshot.canonicalAlias,
			)
		}

		val seen = HashSet<String>()
		val result = ArrayList<ConnectorThread>()
		for (thread in joinedThreads) {
			if (seen.add(thread.threadId)) {
				result.add(thread)
			}
		}
		for (thread in invitedThreads) {
			if (seen.add(thread.threadId)) {
				result.add(thread)
			}
		}
		return result
	}

	override fun getRecentMessageReadResult(threadId: String, limit: Int): ConnectorMessageReadResult {
		if (isSessionExpired()) return SessionExpired
		if (!isAuthorized()) return LoadFailed
		val snapshots = messageSnapshotClient.getRecentMessages(threadId, limit)
			?: return if (isSessionExpired()) SessionExpired else LoadFailed
		return Success(mapMessages(threadId, snapshots))
	}

	override fun loadOlderMessages(
		threadId: String,
		beforeMessageId: String,
		limit: Int,
	): ConnectorOlderMessageReadResult {
		if (isSessionExpired()) return ConnectorOlderMessageReadResult.SessionExpired
		if (!isAuthorized()) return ConnectorOlderMessageReadResult.LoadFailed
		val page = messageSnapshotClient.loadOlderMessages(threadId, beforeMessageId, limit)
			?: return if (isSessionExpired()) {
				ConnectorOlderMessageReadResult.SessionExpired
			} else {
				ConnectorOlderMessageReadResult.LoadFailed
			}
		return ConnectorOlderMessageReadResult.Success(
			mapMessages(threadId, page.messages),
			page.reachedStart,
		)
	}

	private fun mapMessages(
		threadId: String,
		snapshots: List<MatrixMessageSnapshot>,
	): List<ConnectorMessage> = snapshots.map { snapshot ->
		ConnectorMessage(
			source = source,
			threadId = threadId,
			messageId = snapshot.eventId,
			dateSeconds = snapshot.originServerTimestampSeconds
				.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong())
				.toInt(),
			isOutgoing = snapshot.isOutgoing,
			text = snapshot.bodyText,
			sourceMessageOrder = snapshot.originServerTimestampSeconds,
			type = snapshot.type,
			decryptionSessionId = snapshot.decryptionSessionId,
			isEdited = snapshot.isEdited,
			isReply = snapshot.isReply,
			replyReference = snapshot.replyReference,
			reactions = snapshot.reactions,
			attachment = snapshot.attachment,
			receiptState = snapshot.receiptState,
			membershipChange = snapshot.membershipChange,
			sender = if (snapshot.type == ConnectorMessageType.MEMBERSHIP ||
				snapshot.isOutgoing &&
				!snapshot.isEmote
			) {
				null
			} else {
				senderLabel(snapshot)
			},
			isEmote = snapshot.isEmote,
			isHighlighted = snapshot.isHighlighted,
			isNotice = snapshot.isNotice,
			isLocation = snapshot.isLocation,
			locationUri = snapshot.locationUri,
			poll = snapshot.poll,
			threadRootId = snapshot.threadRootId,
			senderId = snapshot.senderId.takeIf { !snapshot.isOutgoing && it.isNotBlank() },
		)
	}

	private fun senderLabel(snapshot: MatrixMessageSnapshot): String =
		snapshot.senderDisplayName?.takeIf { it.isNotBlank() } ?: snapshot.senderId

	override fun sendText(threadId: String, text: String): Boolean {
		if (!isAuthorized()) return false
		return messageSendClient.sendTextMessage(threadId, text)
	}

	override fun sendEmote(threadId: String, replyToMessageId: String?, text: String): Boolean {
		if (!isAuthorized() || replyToMessageId?.isBlank() == true) return false
		return messageSendClient.sendEmoteMessage(threadId, replyToMessageId, text)
	}

	override fun sendReply(threadId: String, replyToMessageId: String, text: String): Boolean {
		if (!isAuthorized() || replyToMessageId.isBlank()) return false
		return messageSendClient.sendReplyMessage(threadId, replyToMessageId, text)
	}

	override fun prepareTyping(threadId: String): ConnectorTypingSender.PreparedTyping? {
		if (!isAuthorized()) return null
		val prepared = messageSendClient.prepareTyping(threadId) ?: return null
		return object : ConnectorTypingSender.PreparedTyping {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun send(typing: Boolean, wanted: () -> Boolean) =
				prepared.send(typing) { wanted() && isCurrent() }
		}
	}

	override fun prepareFileSend(threadId: String): ConnectorFileSender.PreparedFileSend? {
		if (!isAuthorized()) return null
		val prepared = messageSendClient.prepareFileMessage(threadId) ?: return null
		return ConnectorFileSender.PreparedFileSend { bytes, name, mime ->
			isAuthorized() && prepared.send(bytes, name, mime)
		}
	}

	override fun sendImage(
		threadId: String,
		imageBytes: ByteArray,
		fileName: String,
		mimeType: String,
	): Boolean {
		if (!isAuthorized()) return false
		return messageSendClient.sendImageMessage(threadId, imageBytes, fileName, mimeType)
	}

	override fun markThreadRead(threadId: String): Boolean {
		if (!isAuthorized()) return false
		return messageSendClient.markRead(threadId)
	}

	override fun prepareMarkAllRead(): ConnectorReadMarker.PreparedMarkAllRead? {
		if (!isAuthorized()) return null
		val prepared = messageSendClient.prepareMarkAllRead() ?: return null
		return ConnectorReadMarker.PreparedMarkAllRead { onRead ->
			isAuthorized() && prepared.markAllRead(onRead)
		}
	}

	override fun prepareMarkUnread(threadId: String): ConnectorUnreadMarker.PreparedMarkUnread? {
		if (!isAuthorized()) return null
		val prepared = messageSendClient.prepareMarkUnread(threadId) ?: return null
		return object : ConnectorUnreadMarker.PreparedMarkUnread {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun markUnread() = isCurrent() && prepared.markUnread()
		}
	}

	override fun prepareFavourite(threadId: String) =
		if (isAuthorized()) messageSendClient.prepareFavourite(threadId) else null

	override fun prepareAcceptInvitation(
		threadId: String,
	): ConnectorRoomInvitationAccepter.PreparedAccept? {
		if (!isAuthorized()) return null
		val prepared = roomSnapshotClient.prepareAcceptInvitation(threadId) ?: return null
		return object : ConnectorRoomInvitationAccepter.PreparedAccept {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun accept() = isCurrent() && prepared.accept()
		}
	}

	override fun prepareDeclineInvitation(
		threadId: String,
	): ConnectorRoomInvitationDecliner.PreparedDecline? {
		if (!isAuthorized()) return null
		val prepared = roomSnapshotClient.prepareDeclineInvitation(threadId) ?: return null
		return object : ConnectorRoomInvitationDecliner.PreparedDecline {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun decline() = isCurrent() && prepared.decline()
		}
	}

	override fun prepareDirectChat(userId: String): PreparedDirectChat? {
		if (!isAuthorized()) return null
		val prepared = roomSnapshotClient.prepareDirectChat(userId) ?: return null
		return object : PreparedDirectChat {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun start() = if (isCurrent()) prepared.start() else null
		}
	}

	override fun prepareLeave(threadId: String): ConnectorRoomLeaver.PreparedLeave? {
		if (!isAuthorized()) return null
		val prepared = messageSendClient.prepareLeave(threadId) ?: return null
		return object : ConnectorRoomLeaver.PreparedLeave {
			override fun isCurrent() = isAuthorized() && prepared.isCurrent()
			override fun leave() = isCurrent() && prepared.leave()
		}
	}

	override fun deleteMessage(threadId: String, messageId: String): Boolean {
		if (!isAuthorized()) return false
		return messageSendClient.deleteMessage(threadId, messageId)
	}

	override fun editTextMessage(threadId: String, messageId: String, text: String): Boolean {
		if (!isAuthorized() || text.isBlank()) return false
		return messageSendClient.editTextMessage(threadId, messageId, text)
	}

	override fun sendReaction(threadId: String, messageId: String, reaction: String): Boolean {
		if (!isAuthorized() || reaction.isBlank()) return false
		return messageSendClient.sendReaction(threadId, messageId, reaction)
	}

	override fun removeReaction(threadId: String, messageId: String, reaction: String): Boolean {
		if (!isAuthorized() || reaction.isBlank()) return false
		return messageSendClient.removeReaction(threadId, messageId, reaction)
	}

	override fun sendPollResponse(threadId: String, messageId: String, answerId: String): Boolean =
		isAuthorized() && messageSendClient.sendPollResponse(threadId, messageId, answerId)

	override fun observeRoom(
		threadId: String,
		onUpdate: () -> Unit,
	): ConnectorRoomObserver.RoomSubscription? =
		if (isAuthorized()) messageSnapshotClient.observeRoom(threadId, onUpdate) else null

	override fun observeTyping(
		threadId: String,
		onTypingChanged: (isTyping: Boolean) -> Unit,
	): ConnectorTypingObserver.TypingSubscription? =
		if (isAuthorized()) messageSnapshotClient.observeTyping(threadId, onTypingChanged) else null

	override fun loadThumbnail(
		threadId: String,
		messageId: String,
		attachment: ConnectorAttachmentMetadata?,
		maxWidth: Int,
		maxHeight: Int,
	): ByteArray? {
		if (!isAuthorized() || attachment == null) return null
		return messageSnapshotClient.getMediaThumbnail(attachment, maxWidth, maxHeight)
	}

	override fun downloadFile(
		threadId: String,
		messageId: String,
		attachment: ConnectorAttachmentMetadata,
		destinationDir: File,
		isCancelled: () -> Boolean,
	): ConnectorFileDownloader.DownloadResult {
		if (!isAuthorized()) {
			return ConnectorFileDownloader.DownloadResult.Failure(
				ConnectorFileDownloader.FailureCause.LOGGED_OUT,
			)
		}
		val client = fileDownloadClient
			?: (messageSendClient as? MatrixFileDownloadClient)
			?: (messageSnapshotClient as? MatrixFileDownloadClient)
			?: return ConnectorFileDownloader.DownloadResult.Failure(
				ConnectorFileDownloader.FailureCause.NOT_FOUND,
			)
		return client.downloadFile(attachment, destinationDir, isCancelled)
	}

	private fun mediaKind(message: MatrixMessageSnapshot): ConnectorMediaKind? {
		if (message.isAudio) return ConnectorMediaKind.AUDIO
		if (message.type != ConnectorMessageType.FILE) return null
		val mimeType = message.attachment?.mimeType?.trim() ?: return null
		val isVideo = mimeType.matches(MIME_TYPE_REGEX) &&
			mimeType.startsWith("video/", ignoreCase = true)
		return if (isVideo) ConnectorMediaKind.VIDEO else null
	}

	companion object {
		private const val IGNORED_PREVIEW_WINDOW = 50
		private val MIME_TYPE_REGEX = Regex("[a-zA-Z0-9.+_-]+/[a-zA-Z0-9.+_-]+")

		/** Overall wall-clock budget for [getRecentThreads]'s per-room preview loop (MX-034). */
		const val DEFAULT_RECENT_THREADS_BUDGET_MS: Long = 10_000L

		/** Maximum invitations returned alongside joined rooms in [getRecentThreads] (MX-062). */
		const val DEFAULT_INVITATION_LIMIT: Int = 10
	}
}
