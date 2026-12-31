package org.briarproject.briar.api.connector

/** Removes a member from a joined group room, never a direct chat; preparation does no IO. */
interface ConnectorRoomMemberRemover {
	fun prepareMemberRemoval(threadId: String): PreparedRemoval?

	interface PreparedRemoval {
		fun isCurrent(): Boolean

		fun canRemove(): Boolean

		fun remove(userId: String): RemoveResult
	}

	enum class RemoveResult { REMOVED, NOT_MEMBER, FORBIDDEN, OFFLINE, SESSION_LOST, FAILED }
}
