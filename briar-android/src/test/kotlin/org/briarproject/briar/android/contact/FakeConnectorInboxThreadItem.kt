package org.briarproject.briar.android.contact

import org.briarproject.briar.api.connector.ConnectorMediaKind
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSource

internal data class FakeConnectorInboxThreadItem(
	override val connectorSource: ConnectorSource = ConnectorSource("messenger", "Messenger"),
	override val connectorThreadId: String = "123",
	override val title: String = "synthetic title",
	override val latestActivityMillis: Long = 42L,
	override val previewText: String = "",
	override val previewType: ConnectorMessageType = ConnectorMessageType.TEXT,
	override val isLastMessageOutgoing: Boolean = false,
	override val unreadCount: Int? = null,
	override val isMarkedUnread: Boolean? = null,
	override val isInvited: Boolean = false,
	override val isDirect: Boolean? = null,
	override val previewMediaKind: ConnectorMediaKind? = null,
	override val isMuted: Boolean? = null,
	override val unreadMentionCount: Int? = null,
) : ConnectorInboxThreadItem
