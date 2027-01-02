package org.briarproject.briar.matrix

import org.briarproject.briar.api.connector.ConnectorReplyReference
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMembershipChange
import org.briarproject.briar.api.connector.ConnectorMessageReceiptState
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorPoll
import org.briarproject.briar.api.connector.ConnectorReactionSummary
import org.briarproject.briar.api.connector.ConnectorRoomObserver.RoomSubscription
import org.briarproject.briar.api.connector.ConnectorTypingObserver.TypingSubscription

/**
 * Narrow, fakeable boundary over recent-message reading for one joined Matrix room on an SDK
 * client retained by a prior [MatrixLoginClient.login] or [MatrixLoginClient.restore], mirroring
 * [MatrixRoomSnapshotClient]'s isolation (MX-006A): a message-read regression can't block room
 * listing, login, restore, or logout.
 *
 * `docs/plans/mx007_m3_item2_timeline_scoping.md` records the pinned `sdk-android:26.08.05`
 * shape this boundary is designed against, verified over javap against the pinned AAR:
 * `Room.timeline(Continuation)` is a suspend function returning a `Timeline`, and `Timeline`
 * exposes no synchronous "current items" call, only `addListener(TimelineListener)`, whose
 * `onUpdate(List<TimelineDiff>)` delivers the initial snapshot asynchronously. The reflective
 * implementation bridges that the same way
 * `ReflectiveMatrixHomeserverDiscoveryClient` already bridges `Client.login`'s suspend
 * `Continuation` to a blocking call. `MatrixRoomConnector` consumes this interface for bounded
 * message reads; the reflective implementation may request one backward page before taking the
 * latest [limit] mapped messages.
 */
interface MatrixMessageSnapshotClient {
	fun retryDecryption(roomId: String, sessionId: String): Boolean = false

	/**
	 * Returns the most recent messages in [roomId], oldest-first, bounded to [limit]. Returns
	 * null, never throws, when no session is retained, [roomId] cannot be found, or timeline
	 * loading or backward pagination fails, so callers can distinguish "load failed" from
	 * "loaded, zero messages". A non-positive [limit] returns an empty list immediately.
	 */
	fun getRecentMessages(roomId: String, limit: Int): List<MatrixMessageSnapshot>?

	/** Requests messages before [beforeMessageId]; null means the request or anchor lookup failed. */
	fun loadOlderMessages(
		roomId: String,
		beforeMessageId: String,
		limit: Int,
	): MatrixOlderMessagePage? = null

	/**
	 * Subscribes to live timeline updates for [roomId] (MX-045). Returns null if no session
	 * is retained or [roomId] cannot be observed.
	 */
	fun observeRoom(roomId: String, onUpdate: () -> Unit): RoomSubscription? = null

	/**
	 * Subscribes to typing notifications for [roomId] (MX-047). Returns null if no session
	 * is retained or [roomId] cannot be observed.
	 */
	fun observeTyping(
		roomId: String,
		onTypingChanged: (isTyping: Boolean) -> Unit,
	): TypingSubscription? = null

	/**
	 * Loads a media thumbnail for [attachment] bounded to [width] and [height] (MX-055).
	 */
	fun getMediaThumbnail(
		attachment: ConnectorAttachmentMetadata,
		width: Int,
		height: Int,
	): ByteArray? = null

	/**
	 * Loads a media thumbnail for [mediaUrl] bounded to [width] and [height] (MX-055).
	 */
	fun getMediaThumbnail(mediaUrl: String, width: Int, height: Int): ByteArray? =
		getMediaThumbnail(ConnectorAttachmentMetadata(uri = mediaUrl), width, height)
}

/**
 * One Matrix room message mapped to plain fields so a connector can build a connector-neutral
 * message row without depending on raw Matrix SDK types.
 */
data class MatrixMessageSnapshot(
	val eventId: String,
	val senderId: String,
	val bodyText: String,
	val originServerTimestampSeconds: Long,
	val isOutgoing: Boolean,
	val type: ConnectorMessageType = ConnectorMessageType.TEXT,
	val isEdited: Boolean = false,
	val isReply: Boolean = false,
	val replyReference: ConnectorReplyReference? = null,
	val reactions: List<ConnectorReactionSummary> = emptyList(),
	val attachment: ConnectorAttachmentMetadata? = null,
	val receiptState: ConnectorMessageReceiptState = ConnectorMessageReceiptState.UNKNOWN,
	val hasPeerReceipt: Boolean = false,
	val senderDisplayName: String? = null,
	val isEmote: Boolean = false,
	val isHighlighted: Boolean = false,
	val isNotice: Boolean = false,
	val isAudio: Boolean = false,
	val decryptionSessionId: String? = null,
	val membershipChange: ConnectorMembershipChange? = null,
	val isLocation: Boolean = false,
	val locationUri: String? = null,
	val poll: ConnectorPoll? = null,
	val threadRootId: String? = null,
) {
	val senderName: String?
		get() = senderDisplayName
	val isAction: Boolean
		get() = isEmote
}

/** The newly loaded messages and the SDK's end-of-history result. */
data class MatrixOlderMessagePage(
	val messages: List<MatrixMessageSnapshot>,
	val reachedStart: Boolean,
)
