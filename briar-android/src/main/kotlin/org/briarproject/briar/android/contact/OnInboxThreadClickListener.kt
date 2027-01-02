package org.briarproject.briar.android.contact

import android.view.View

interface OnInboxThreadClickListener {

	fun onBriarItemClick(view: View, item: ContactListItem)

	fun onConnectorItemClick(view: View, item: ConnectorInboxThreadItem)

	fun canMarkConnectorThreadUnread(item: ConnectorInboxThreadItem): Boolean = false

	fun onMarkConnectorThreadUnread(item: ConnectorInboxThreadItem) = Unit

	fun canMarkConnectorThreadRead(item: ConnectorInboxThreadItem): Boolean = false

	fun onMarkConnectorThreadRead(item: ConnectorInboxThreadItem) = Unit

	fun canLeaveConnectorThread(item: ConnectorInboxThreadItem): Boolean = false

	fun onLeaveConnectorThread(item: ConnectorInboxThreadItem) = Unit

	fun canToggleConnectorThreadMute(item: ConnectorInboxThreadItem): Boolean = false

	fun onToggleConnectorThreadMute(item: ConnectorInboxThreadItem) = Unit

	fun canToggleConnectorThreadFavourite(item: ConnectorInboxThreadItem): Boolean = false

	fun onToggleConnectorThreadFavourite(item: ConnectorInboxThreadItem) = Unit
}
