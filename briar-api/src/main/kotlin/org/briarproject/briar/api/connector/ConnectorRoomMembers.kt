package org.briarproject.briar.api.connector

/** Opt-in bounded room member listing; preparation captures the session without remote IO. */
interface ConnectorRoomMembers {
	fun prepareRoomMembers(threadId: String): PreparedMembers?

	interface PreparedMembers {
		fun isCurrent(): Boolean

		/** Bounded blocking fetch of up to [limit] joined/invited members, or null on failure. */
		fun loadMembers(limit: Int): MemberPage?
	}

	data class MemberPage(val members: List<Member>, val hasMore: Boolean = false)

	data class Member(
		val userId: String,
		val displayName: String?,
		val membership: Membership,
		val role: Role = Role.MEMBER,
	) {
		val label: String
			get() = displayName?.trim()?.takeIf { it.isNotEmpty() } ?: userId
	}

	enum class Membership { JOINED, INVITED }

	/** Suggested by the member's power level; [MEMBER] also covers an unknown role. */
	enum class Role { ADMIN, MODERATOR, MEMBER }
}
