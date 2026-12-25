package org.briarproject.briar.android.contact

import org.briarproject.briar.R
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.ACCOUNT_UNAVAILABLE
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.EMPTY
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.LOAD_FAILED
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.LOADING
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.NONE
import org.briarproject.briar.android.contact.ConnectorInboxAvailabilityState.SESSION_EXPIRED
import org.briarproject.briar.api.connector.ConnectorSources

/** [id] is persisted across restarts; do not change existing values. */
sealed class InboxSourceFilter(val id: String) {

	abstract fun matches(item: InboxThreadItem): Boolean

	open fun emptyText(state: ConnectorInboxAvailabilityState): Int = when (state) {
		LOADING -> R.string.connector_inbox_loading
		SESSION_EXPIRED -> R.string.connector_inbox_session_expired
		ACCOUNT_UNAVAILABLE -> R.string.connector_inbox_account_unavailable
		LOAD_FAILED -> R.string.connector_inbox_load_failed
		EMPTY, NONE -> R.string.connector_inbox_empty
	}

	open fun emptyAction(state: ConnectorInboxAvailabilityState): Int =
		if (state == SESSION_EXPIRED) R.string.connector_reconnect else 0

	object All : InboxSourceFilter("all") {
		override fun matches(item: InboxThreadItem): Boolean = true
		override fun emptyText(state: ConnectorInboxAvailabilityState): Int =
			ContactListFragment.emptyTextForState(state)
		override fun emptyAction(state: ConnectorInboxAvailabilityState): Int =
			ContactListFragment.emptyActionTextForState(state)
	}

	object Matrix : InboxSourceFilter(ConnectorSources.MATRIX_ID) {
		override fun matches(item: InboxThreadItem): Boolean =
			item.connectorSource?.id == ConnectorSources.MATRIX_ID
	}

	object Telegram : InboxSourceFilter(ConnectorSources.TELEGRAM_ID) {
		override fun matches(item: InboxThreadItem): Boolean =
			item.connectorSource?.id == ConnectorSources.TELEGRAM_ID
	}

	object Briar : InboxSourceFilter("briar") {
		override fun matches(item: InboxThreadItem): Boolean = item.connectorSource == null
		override fun emptyText(state: ConnectorInboxAvailabilityState): Int = R.string.no_contacts
		override fun emptyAction(state: ConnectorInboxAvailabilityState): Int =
			R.string.no_contacts_action
	}

	companion object {
		/** Unknown ids and disabled connector sources fall back to [All]. */
		fun restore(id: String?, enabledSourceIds: Collection<String>): InboxSourceFilter = when (id) {
			Briar.id -> Briar
			Matrix.id -> if (id in enabledSourceIds) Matrix else All
			Telegram.id -> if (id in enabledSourceIds) Telegram else All
			else -> All
		}
	}
}
