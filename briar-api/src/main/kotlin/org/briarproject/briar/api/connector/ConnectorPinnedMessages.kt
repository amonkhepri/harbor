package org.briarproject.briar.api.connector

/** Opt-in read of a room's pinned message IDs; preparation captures the session without IO. */
interface ConnectorPinnedMessages {
	fun preparePinnedMessages(threadId: String): PreparedPinned?

	interface PreparedPinned {
		fun isCurrent(): Boolean

		/** Blocking. Distinct IDs in room order, or null if unavailable. Fetches no history. */
		fun pinnedMessageIds(): List<String>?
	}
}
