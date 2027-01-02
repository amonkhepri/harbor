package org.briarproject.briar.matrix

import org.briarproject.briar.api.connector.ConnectorFileSender.PreparedFileSend
import org.briarproject.briar.api.connector.ConnectorReadMarker.PreparedMarkAllRead
import org.briarproject.briar.api.connector.ConnectorRoomLeaver.PreparedLeave
import org.briarproject.briar.api.connector.ConnectorUnreadMarker.PreparedMarkUnread

/**
 * Narrow, fakeable boundary over sending one plain-text message or one image attachment into an
 * already-joined Matrix room on an SDK client retained by a prior [MatrixLoginClient.login] or
 * [MatrixLoginClient.restore] (MX-013 text, MX-014 image), mirroring [MatrixMessageSnapshotClient]'s
 * isolation: a send failure can't affect room listing or message reading.
 *
 * The pinned `sdk-android:26.08.05` shape, verified over javap against the pinned AAR:
 * `Timeline.createMessageContent(MessageType)` is a synchronous call that builds a
 * `RoomMessageEventContentWithoutRelation` from `MessageType.Text(TextMessageContent(body,
 * formatted))`, and the suspend `Timeline.send(content)` then fires it, returning an owned
 * `SendHandle`. Image attachments instead use the synchronous `Timeline.sendImage(UploadParameters,
 * UploadSource?, ImageInfo)`, which returns an owned `SendAttachmentJoinHandle`; its suspend
 * `join()` is awaited to learn success or failure. The reflective implementation bridges both
 * suspend calls the same way `ReflectiveMatrixHomeserverDiscoveryClient` already bridges
 * `Room.timeline()`. File attachments use `Timeline.sendFile(UploadParameters, FileInfo)`
 * and the same owned join handle (verified against the 26.08.05 AAR for MX-017). Marking a room
 * read instead uses the suspend `Room.markAsRead(ReceiptType)`, which returns `Unit` (verified
 * against the 26.08.05 AAR for MX-019).
 */
interface MatrixMessageSendClient {
	fun prepareTyping(
		roomId: String,
	): org.briarproject.briar.api.connector.ConnectorTypingSender.PreparedTyping? = null

	fun prepareLeave(roomId: String): PreparedLeave? = null

	fun prepareMarkUnread(roomId: String): PreparedMarkUnread? = null

	fun prepareFavourite(roomId: String): ((Boolean) -> Boolean)? = null

	/** Captures the retained SDK session before provider IO; unsupported clients fail closed. */
	fun prepareFileMessage(roomId: String): PreparedFileSend? = null

	/**
	 * Sends [text] as a plain-text message into [roomId]. Returns true on success, false --
	 * never throwing -- when no session is retained, [roomId] cannot be found, or the SDK send
	 * call fails.
	 */
	fun sendTextMessage(roomId: String, text: String): Boolean

	/**
	 * Sends [text] into [roomId] as a reply to [inReplyToEventId] (MX-057) via the pinned SDK's
	 * suspend `Timeline.sendReply(RoomMessageEventContentWithoutRelation, String)`. Returns false
	 * -- never throwing -- under the same conditions as [sendTextMessage]; unsupported clients
	 * fail closed.
	 */
	fun sendReplyMessage(roomId: String, inReplyToEventId: String, text: String): Boolean = false

	/**
	 * Sends [text] into [roomId] as an emote (MX-466), as a reply when [inReplyToEventId] is set.
	 * Returns false -- never throwing -- under the same conditions as [sendTextMessage];
	 * unsupported clients fail closed.
	 */
	fun sendEmoteMessage(roomId: String, inReplyToEventId: String?, text: String): Boolean = false

	/**
	 * Sends [imageBytes] as a single image attachment into [roomId] as [fileName] with content
	 * type [mimeType]. Returns true on success, false -- never throwing -- when no session is
	 * retained, [roomId] cannot be found, or the SDK send call fails.
	 */
	fun sendImageMessage(
		roomId: String,
		imageBytes: ByteArray,
		fileName: String,
		mimeType: String,
	): Boolean

	/**
	 * Marks [roomId] read with a public read receipt. Returns true on success, false -- never
	 * throwing -- when no session is retained, [roomId] cannot be found, or the SDK call fails.
	 */
	fun markRead(roomId: String): Boolean

	/** Session-bound [markRead] of every unread joined room. */
	fun prepareMarkAllRead(): PreparedMarkAllRead? = null

	/**
	 * Deletes [eventId] from [roomId]. Returns true on success, false -- never
	 * throwing -- when no session is retained, [roomId] cannot be found, or the SDK call fails.
	 */
	fun deleteMessage(roomId: String, eventId: String): Boolean

	/**
	 * Replaces the body of the user's own text event [eventId] in [roomId] with [text] (MX-058).
	 * Returns false -- never throwing -- when the event is not an own editable text message or
	 * the SDK call fails. Unsupported clients fail closed.
	 */
	fun editTextMessage(roomId: String, eventId: String, text: String): Boolean = false

	/**
	 * Adds [reaction] to [eventId] in [roomId] (MX-059) via the pinned SDK's
	 * suspend `Timeline.toggleReaction(EventOrTransactionId, String)`. Returns false
	 * -- never throwing -- under the same conditions as [sendTextMessage]; unsupported clients
	 * fail closed.
	 */
	fun sendReaction(roomId: String, eventId: String, reaction: String): Boolean = false

	/**
	 * Removes the user's own [reaction] from [eventId] in [roomId] (MX-060) via the pinned SDK's
	 * suspend `Timeline.toggleReaction(EventOrTransactionId, String)`. Returns false
	 * -- never throwing -- under the same conditions as [sendTextMessage]; unsupported clients
	 * fail closed.
	 */
	fun removeReaction(roomId: String, eventId: String, reaction: String): Boolean = false

	fun sendPollResponse(roomId: String, eventId: String, answerId: String): Boolean = false
}
