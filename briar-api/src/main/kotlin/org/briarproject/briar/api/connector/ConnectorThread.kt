package org.briarproject.briar.api.connector

data class ConnectorThread(
	val source: ConnectorSource,
	val threadId: String,
	val title: String,
	val latestActivityDateSeconds: Int,
	val latestMessageText: String,
	val isLatestMessageOutgoing: Boolean,
	val latestMessageType: ConnectorMessageType,
	val unreadCount: Int? = null,
	val isMarkedUnread: Boolean? = null,
	val topic: String? = null,
	val isInvited: Boolean = false,
	/** True for a direct chat, false for a group room, null when unknown. */
	val isDirect: Boolean? = null,
	/** True for an end-to-end encrypted room, false for a plain one, null when unknown. */
	val isEncrypted: Boolean? = null,
	val memberCount: Int? = null,
	val canonicalAlias: String? = null,
	val latestMediaKind: ConnectorMediaKind? = null,
	/** Name or account ID of an incoming latest message's sender; private, never log it. */
	val latestSenderLabel: String? = null,
	/** Null when unknown. */
	val isFavourite: Boolean? = null,
	/** Unread messages mentioning the user, null when unknown. */
	val unreadMentionCount: Int? = null,
)

enum class ConnectorMediaKind {
	AUDIO,
	VIDEO,
}
