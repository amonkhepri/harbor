package org.briarproject.briar.api.connector

/** Opt-in removal of another member from a group room; preparation performs no remote IO. */
interface ConnectorRoomMemberRemover {
	fun prepareMemberRemoval(threadId: String): PreparedRemoval?

	interface PreparedRemoval {
		fun isCurrent(): Boolean

		/** Blocking read: true only for a joined group room, never a direct chat. */
		fun canRemove(): Boolean

		fun remove(userId: String): RemoveResult
	}

	enum class RemoveResult { REMOVED, NOT_MEMBER, FORBIDDEN, OFFLINE, SESSION_LOST, FAILED }
}
