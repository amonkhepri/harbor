package org.briarproject.briar.api.connector

/** Opt-in room invitation by user ID, bound to the active session. */
interface ConnectorRoomInviter {
	fun prepareRoomInvite(threadId: String): PreparedInvite?

	interface PreparedInvite {
		fun isCurrent(): Boolean
		fun invite(userId: String): InviteResult
	}

	enum class InviteResult {
		INVITED,
		ALREADY_MEMBER,
		ALREADY_INVITED,
		FORBIDDEN,
		OFFLINE,
		SESSION_LOST,
		FAILED,
	}
}
