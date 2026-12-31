package org.briarproject.briar.api.connector

/** Bans a member from a joined group room, never a direct chat; preparation does no IO. */
interface ConnectorRoomMemberBanner {
	fun prepareMemberBan(threadId: String): PreparedBan?

	interface PreparedBan {
		fun isCurrent(): Boolean

		/** Blocking read of whether this account may ban in the room. */
		fun canBan(): Boolean

		/** [ConnectorRoomMemberRemover.RemoveResult.REMOVED] means the member is now banned. */
		fun ban(userId: String): ConnectorRoomMemberRemover.RemoveResult
	}
}
