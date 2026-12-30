package org.briarproject.briar.api.connector

/** Opt-in user ignore/unignore bound to the active connector session. */
interface ConnectorUserIgnorer {
	fun prepareUserIgnore(): PreparedUserIgnore?
	fun confirmedIgnored(): Set<String>? // Null until read or changed in the current session.

	/** [listener] runs, on any thread, when this connector's confirmed set really changes. */
	fun observeIgnored(listener: () -> Unit): AutoCloseable

	interface PreparedUserIgnore {
		fun isCurrent(): Boolean
		fun ignoredUsers(): Set<String>?
		fun ignoreUser(userId: String): IgnoreResult
		fun unignoreUser(userId: String): IgnoreResult
	}

	enum class IgnoreResult {
		IGNORED,
		UNIGNORED,
		ALREADY_IGNORED,
		NOT_IGNORED,
		OWN_ACCOUNT,
		OFFLINE,
		SESSION_LOST,
		FAILED,
	}
}
