package org.briarproject.briar.api.connector

/** Opt-in access to a room's pinned messages; preparation captures the session without IO. */
interface ConnectorPinnedMessages {
	fun preparePinnedMessages(threadId: String): PreparedPinned?

	interface PreparedPinned {
		fun isCurrent(): Boolean

		/** Blocking. Distinct IDs in room order, or null if unavailable. Fetches no history. */
		fun pinnedMessageIds(): List<String>?

		/** Blocking, like [setPinned]. Null if unavailable. */
		fun pinState(): PinState? = null

		fun setPinned(messageId: String, pinned: Boolean): PinResult = PinResult.FAILED
	}

	data class PinState(val canPin: Boolean, val pinnedIds: List<String>)

	/** UNCHANGED means the message was already in the requested state. */
	enum class PinResult { CHANGED, UNCHANGED, FORBIDDEN, FAILED, SESSION_LOST }
}
