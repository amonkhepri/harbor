package org.briarproject.briar.android.contact

import org.briarproject.briar.api.connector.ConnectorMediaKind
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorThread

/**
 * Connector-neutral [ConnectorInboxThreadItem] backed by the string thread id
 * and source already carried by [ConnectorThread]. It makes no assumption
 * that the thread id is numeric, so it works for Telegram and connectors such
 * as Matrix whose room ids are opaque strings.
 */
data class GenericConnectorInboxThreadItem(
	override val connectorSource: ConnectorSource,
	override val connectorThreadId: String,
	override val title: String,
	override val latestActivityMillis: Long,
	override val previewText: String,
	override val isLastMessageOutgoing: Boolean,
	override val previewType: ConnectorMessageType,
	override val unreadCount: Int? = null,
	override val isMarkedUnread: Boolean? = null,
	override val isInvited: Boolean = false,
	override val isDirect: Boolean? = null,
	override val previewMediaKind: ConnectorMediaKind? = null,
	override val isMuted: Boolean? = null,
	override val previewSenderLabel: String? = null,
	override val isFavourite: Boolean? = null,
	override val unreadMentionCount: Int? = null,
) : ConnectorInboxThreadItem {

	constructor(thread: ConnectorThread, isMuted: Boolean? = null) : this(
		thread.source,
		thread.threadId,
		thread.title,
		thread.latestActivityDateSeconds * 1000L,
		cleanPreviewText(thread.latestMessageText),
		thread.isLatestMessageOutgoing,
		thread.latestMessageType,
		thread.unreadCount,
		thread.isMarkedUnread,
		thread.isInvited,
		thread.isDirect,
		thread.latestMediaKind,
		isMuted,
		thread.latestSenderLabel,
		thread.isFavourite,
		thread.unreadMentionCount,
	)
}

private val whitespaceRegex = Regex("\\s+")

internal fun cleanPreviewText(text: String): String = text.replace(whitespaceRegex, " ").trim()
