package org.briarproject.briar.android.connector

import android.content.res.Resources
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorMembershipChange
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReceiptState
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorPoll
import org.briarproject.briar.api.connector.ConnectorReplyReference
import org.briarproject.briar.api.connector.ConnectorReactionSummary
import org.briarproject.briar.api.connector.ConnectorSource
import java.io.File

enum class ConnectorLocalEchoStatus { PENDING, SENT, FAILED }

enum class ConnectorDownloadState { IDLE, DOWNLOADING, DOWNLOADED, FAILED }

data class ConnectorConversationMessageItem(
	val connectorSource: ConnectorSource,
	val connectorThreadId: String,
	val connectorMessageId: String,
	val dateMillis: Long,
	val isOutgoing: Boolean,
	val text: String,
	val type: ConnectorMessageType,
	val isEdited: Boolean = false,
	val isReply: Boolean = false,
	val reactions: List<ConnectorReactionSummary> = emptyList(),
	val localEchoStatus: ConnectorLocalEchoStatus? = null,
	val attachment: ConnectorAttachmentMetadata? = null,
	val downloadState: ConnectorDownloadState? = null,
	val downloadedFile: File? = null,
	val downloadFailureCause: ConnectorFileDownloader.FailureCause? = null,
	val receiptState: ConnectorMessageReceiptState = ConnectorMessageReceiptState.UNKNOWN,
	val sender: String? = null,
	val isEmote: Boolean = false,
	val isHighlighted: Boolean = false,
	val isNotice: Boolean = false,
	val replyReference: ConnectorReplyReference? = null,
	val decryptionSessionId: String? = null,
	val senderId: String? = null,
	val membershipChange: ConnectorMembershipChange? = null,
	val isLocation: Boolean = false,
	val locationUri: String? = null,
	val poll: ConnectorPoll? = null,
	val threadRootId: String? = null,
) {
	val senderLabel: String?
		get() = sender
	val isAction: Boolean
		get() = isEmote

	val stableId: String
		get() = "${connectorSource.id}:$connectorThreadId:$connectorMessageId" +
			if (localEchoStatus != null) ":local" else ""

	companion object {
		// No third `messageId` tiebreak: `sortedWith` is stable, and connector clients already
		// return messages in true chronological (oldest-first) order, so any tie on
		// (dateSeconds, sourceMessageOrder) is best resolved by preserving input order rather
		// than by comparing opaque message ids as strings. That matters for Matrix, whose
		// `sourceMessageOrder` (MatrixRoomConnector.kt) is the same second-truncated origin
		// server timestamp as `dateSeconds`, so same-second messages tie on both keys; a
		// `messageId` string tiebreak would then sort by the Matrix event id's opaque hash
		// instead of the server's true timeline order, silently reordering same-second
		// messages on screen. Telegram is unaffected: its `sourceMessageOrder` is set to the
		// same raw id used for `messageId` (ReflectiveTelegramTdlibMessageClient.kt), so a tie
		// on `sourceMessageOrder` already implies a tie on `messageId` there.
		private val byDateAscending = compareBy<ConnectorMessage> {
			it.dateSeconds
		}.thenBy {
			it.sourceMessageOrder
		}

		fun fromMessages(messages: List<ConnectorMessage>): List<ConnectorConversationMessageItem> {
			val items = messages.sortedWith(byDateAscending)
				.filter {
					it.type == ConnectorMessageType.PHOTO ||
						it.type == ConnectorMessageType.FILE ||
						it.type == ConnectorMessageType.DELETED ||
						it.type == ConnectorMessageType.UNDECRYPTABLE ||
						it.type == ConnectorMessageType.STICKER ||
						it.type == ConnectorMessageType.POLL ||
						it.type == ConnectorMessageType.CALL ||
						it.isLocation ||
						it.text.trim().isNotEmpty()
				}
				.map { from(it) }
			if (items.isEmpty()) return emptyList()

			val deduplicated = LinkedHashMap<String, ConnectorConversationMessageItem>()
			for (item in items) {
				val existing = deduplicated[item.stableId]
				deduplicated[item.stableId] = if (existing == null) {
					item
				} else {
					mergeItems(existing, item)
				}
			}
			return deduplicated.values.toList()
		}

		private fun mergeItems(
			first: ConnectorConversationMessageItem,
			second: ConnectorConversationMessageItem,
		): ConnectorConversationMessageItem {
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
				val sender = deletedBase.sender ?: second.sender ?: first.sender
				return deletedBase.copy(
					text = "",
					type = ConnectorMessageType.DELETED,
					isEdited = false,
					isReply = false,
					attachment = null,
					reactions = emptyList(),
					downloadState = null,
					downloadedFile = null,
					downloadFailureCause = null,
					receiptState = receiptState,
					sender = sender,
					senderId = deletedBase.senderId ?: second.senderId ?: first.senderId,
					isEmote = false,
					isHighlighted = false,
					isNotice = false,
					isLocation = false,
					locationUri = null,
					poll = null,
					replyReference = null,
					threadRootId = null,
					decryptionSessionId = null,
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
			val downloadState = second.downloadState ?: first.downloadState
			val downloadedFile = second.downloadedFile ?: first.downloadedFile
			val downloadFailureCause = (second.downloadFailureCause ?: first.downloadFailureCause)
				.takeIf { downloadState == ConnectorDownloadState.FAILED }
			val isReply = second.isReply || first.isReply
			val sender = base.sender ?: second.sender ?: first.sender
			val isEmote = base.isEmote || first.isEmote || second.isEmote
			return base.copy(
				reactions = base.reactions,
				attachment = attachment,
				isReply = isReply,
				replyReference = base.replyReference ?: first.replyReference ?: second.replyReference,
				threadRootId = base.threadRootId ?: first.threadRootId ?: second.threadRootId,
				downloadState = downloadState,
				downloadedFile = downloadedFile,
				downloadFailureCause = downloadFailureCause,
				receiptState = receiptState,
				sender = sender,
				senderId = base.senderId ?: second.senderId ?: first.senderId,
				isEmote = isEmote,
			)
		}

		fun from(message: ConnectorMessage): ConnectorConversationMessageItem {
			val isDeleted = message.type == ConnectorMessageType.DELETED
			return ConnectorConversationMessageItem(
				connectorSource = message.source,
				connectorThreadId = message.threadId,
				connectorMessageId = message.messageId,
				dateMillis = message.dateSeconds * 1000L,
				isOutgoing = message.isOutgoing,
				text = if (isDeleted) "" else message.text,
				type = message.type,
				isEdited = !isDeleted && message.isEdited,
				isReply = !isDeleted && message.isReply,
				reactions = if (isDeleted) emptyList() else message.reactions,
				attachment = if (isDeleted) null else message.attachment,
				receiptState = message.receiptState,
				sender = message.sender,
				senderId = message.senderId,
				membershipChange = message.membershipChange,
				isEmote = !isDeleted && message.isEmote,
				isHighlighted = !isDeleted && message.isHighlighted,
				isNotice = !isDeleted && message.isNotice,
				isLocation = !isDeleted && message.isLocation,
				locationUri = if (isDeleted) null else message.locationUri,
				poll = if (isDeleted) null else message.poll,
				replyReference = if (isDeleted) null else message.replyReference,
				threadRootId = if (isDeleted) null else message.threadRootId,
				decryptionSessionId = if (isDeleted) null else message.decryptionSessionId,
			)
		}
	}
}

/** For previews and result lists: a location without a body would otherwise show nothing. */
internal fun ConnectorConversationMessageItem.withLocationLabel(
	res: Resources,
): ConnectorConversationMessageItem = if (isLocation && text.isBlank()) {
	copy(text = res.getString(R.string.connector_message_location))
} else {
	this
}

/** A poll's question and answer texts, one per line, without labels or vote counts. */
internal fun ConnectorConversationMessageItem.pollSearchText(): String =
	(listOf(text) + poll?.answers.orEmpty().map { it.text })
		.filter { it.isNotBlank() }
		.joinToString("\n")
