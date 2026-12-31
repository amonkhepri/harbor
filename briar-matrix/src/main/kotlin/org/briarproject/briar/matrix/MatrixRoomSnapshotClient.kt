package org.briarproject.briar.matrix

/**
 * Narrow, fakeable boundary over the joined-room listing on a Matrix SDK
 * client retained by a prior [MatrixLoginClient.login] or
 * [MatrixLoginClient.restore] (MX-006A). Kept isolated from [MatrixLoginClient]
 * so a room-listing regression can't block login/restore/logout.
 */
interface MatrixRoomSnapshotClient {
	fun prepareRoomMembers(
		roomId: String,
	): org.briarproject.briar.api.connector.ConnectorRoomMembers.PreparedMembers? = null

	fun prepareRoomNotifications(
		roomId: String,
	): org.briarproject.briar.api.connector.ConnectorRoomNotifications.PreparedNotifications? = null

	fun prepareJoinRoom(identifier: String): (() -> Boolean)? = null

	fun prepareDirectChat(
		userId: String,
	): org.briarproject.briar.api.connector.ConnectorDirectChatStarter.PreparedDirectChat? = null

	fun prepareCreateGroup(
		name: String,
	): org.briarproject.briar.api.connector.ConnectorDirectChatStarter.PreparedDirectChat? = null

	fun prepareAcceptInvitation(
		roomId: String,
	): org.briarproject.briar.api.connector.ConnectorRoomInvitationAccepter.PreparedAccept? = null

	fun prepareDeclineInvitation(
		roomId: String,
	): org.briarproject.briar.api.connector.ConnectorRoomInvitationDecliner.PreparedDecline? = null

	/**
	 * Returns currently joined, non-space rooms in deterministic order, bounded
	 * to [limit]. Never throws; returns an empty list when no session is
	 * retained or room enumeration fails.
	 */
	fun getJoinedRooms(limit: Int): List<MatrixRoomSnapshot>

	/**
	 * Returns currently invited, non-space rooms in deterministic order, bounded
	 * to [limit] (MX-062). Never throws; returns an empty list when no session is
	 * retained or room enumeration fails.
	 */
	fun getInvitedRooms(limit: Int): List<MatrixRoomSnapshot> = emptyList()

	/** Reads only the requested room's unread count. */
	fun getRoomUnreadCount(roomId: String): Int? = null

	/** Reads only the requested room's topic; null if unavailable or no session is retained. */
	fun getRoomTopic(roomId: String): String? = null

	/** Canonical public alias for the requested room, when available. */
	fun getRoomCanonicalAlias(roomId: String): String? = null

	/** Joined member count for a group room, or null when unavailable. */
	fun getRoomMemberCount(roomId: String): Int? = null

	/** Reads only the requested room's encryption flag; null if unknown or no session is retained. */
	fun getRoomEncryption(roomId: String): Boolean? = null
}

data class MatrixRoomSnapshot(
	val roomId: String,
	val displayName: String,
	val unreadCount: Int? = null,
	val isMarkedUnread: Boolean? = null,
	val topic: String? = null,
	val isInvited: Boolean = false,
	val isDirect: Boolean? = null,
	val isEncrypted: Boolean? = null,
	val memberCount: Int? = null,
	val canonicalAlias: String? = null,
	val isFavourite: Boolean? = null,
	val unreadMentionCount: Int? = null,
)
