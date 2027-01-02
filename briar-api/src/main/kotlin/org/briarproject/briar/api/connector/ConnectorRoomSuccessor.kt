package org.briarproject.briar.api.connector

/** Opt-in read of the room replacing an upgraded one; preparation captures the session without IO. */
interface ConnectorRoomSuccessor {
	fun prepareRoomSuccessor(threadId: String): PreparedSuccessor?

	interface PreparedSuccessor {
		fun isCurrent(): Boolean

		/** Blocking. Null if the room has no successor or it cannot be read. Joins nothing. */
		fun successor(): Successor?
	}

	/** [roomId] is as sent by the room and not validated. */
	data class Successor(val roomId: String, val joined: Boolean)
}
