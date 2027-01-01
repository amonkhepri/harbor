package org.briarproject.briar.api.connector

data class ConnectorMessage(
	val source: ConnectorSource,
	val threadId: String,
	val messageId: String,
	val dateSeconds: Int,
	val isOutgoing: Boolean,
	val text: String,
	val sourceMessageOrder: Long,
	val type: ConnectorMessageType,
	val isEdited: Boolean = false,
	val isReply: Boolean = false,
	val reactions: List<ConnectorReactionSummary> = emptyList(),
	val attachment: ConnectorAttachmentMetadata? = null,
	val receiptState: ConnectorMessageReceiptState = ConnectorMessageReceiptState.UNKNOWN,
	val sender: String? = null,
	val isEmote: Boolean = false,
	val isHighlighted: Boolean = false,
	val isNotice: Boolean = false,
	val replyReference: ConnectorReplyReference? = null,
	val decryptionSessionId: String? = null,
	/** Network account ID of an incoming message's sender; private, never log it. */
	val senderId: String? = null,
	/** Set only on [ConnectorMessageType.MEMBERSHIP] rows, whose [text] names the member. */
	val membershipChange: ConnectorMembershipChange? = null,
	val isLocation: Boolean = false,
	/** A location's URI as received, so unvalidated; private, never log it. */
	val locationUri: String? = null,
	/** Set only on [ConnectorMessageType.POLL] rows whose answers could be read. */
	val poll: ConnectorPoll? = null,
	/** The event that started the thread this message was written in; null outside a thread. */
	val threadRootId: String? = null,
) {
	val senderLabel: String?
		get() = sender
	val isAction: Boolean
		get() = isEmote
}

data class ConnectorPoll(
	val answers: List<ConnectorPollAnswer>,
	val isEnded: Boolean,
	val isSingleChoice: Boolean = false,
) {
	val canVote: Boolean get() = isSingleChoice && !isEnded
}

/** [votes] is null while results are hidden. Voter IDs are never carried here. */
data class ConnectorPollAnswer(
	val text: String,
	val votes: Int?,
	val id: String = "",
	val isOwn: Boolean = false,
)

data class ConnectorReactionSummary(
	val key: String,
	val count: Int,
	val isOwn: Boolean = false,
	/** Matrix user IDs, bounded by [MAX_SENDERS]; empty when sender details are unavailable. */
	val senderIds: List<String> = emptyList(),
) {
	companion object {
		const val MAX_SENDERS = 50
	}
}

enum class ConnectorMessageType {
	TEXT,
	PHOTO,
	FILE,
	DELETED,
	UNDECRYPTABLE,
	STICKER,
	POLL,

	/** A member joining or leaving; not a message, so it never alerts or previews. */
	MEMBERSHIP,

	/** A call invitation or notification; only a trace that it happened, with no call state. */
	CALL,
	;

	/** False for timeline events, which never alert, preview, count as unread or take actions. */
	val isMessage: Boolean
		get() = this != MEMBERSHIP && this != CALL
}

enum class ConnectorMembershipChange {
	JOINED,
	LEFT,
	INVITED,
	REMOVED,
}

enum class ConnectorMessageReceiptState {
	UNKNOWN,
	UNREAD,
	READ,
}

data class ConnectorReplyReference(val eventId: String, val preview: String?)
