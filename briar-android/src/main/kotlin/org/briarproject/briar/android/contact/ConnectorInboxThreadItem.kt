package org.briarproject.briar.android.contact

import org.briarproject.briar.api.connector.ConnectorMediaKind
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorMessageType

interface ConnectorInboxThreadItem : InboxThreadItem {
	override val connectorSource: ConnectorSource

	val connectorThreadId: String

	val title: String

	val previewText: String
	val previewType: ConnectorMessageType
	val previewMediaKind: ConnectorMediaKind?
		get() = null

	val isLastMessageOutgoing: Boolean

	val previewSenderLabel: String?
		get() = null

	val unreadCount: Int?
		get() = null
	val isMarkedUnread: Boolean?
		get() = null

	val unreadMentionCount: Int?
		get() = null

	val isDirect: Boolean?
		get() = null

	val isInvited: Boolean
		get() = false

	val isMuted: Boolean?
		get() = null

	val isFavourite: Boolean?
		get() = null

	override val stableId: String
		get() = "${connectorSource.id}:$connectorThreadId"

	fun hasPreviewText(): Boolean = previewText.isNotEmpty()
}
