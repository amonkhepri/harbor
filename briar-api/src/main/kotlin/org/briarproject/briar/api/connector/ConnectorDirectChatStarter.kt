package org.briarproject.briar.api.connector

/** Direct one-to-one chat creation by user identifier, bound to the active session. */
interface ConnectorDirectChatStarter {
	fun prepareDirectChat(userId: String): PreparedDirectChat?

	interface PreparedDirectChat {
		/** Bounded blocking operation; call off the UI thread. Returns the created thread ID or null on failure. */
		fun start(): String?
		fun isCurrent(): Boolean
	}
}
