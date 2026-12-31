package org.briarproject.briar.api.connector

/** Opt-in capability to mark a joined room as a favourite, or remove that mark. */
interface ConnectorRoomFavouriter {
	/** Captures the current session; null if unavailable. */
	fun prepareFavourite(threadId: String): PreparedFavourite?

	interface PreparedFavourite {
		/** Bounded blocking operation, called off the UI thread. */
		fun setFavourite(favourite: Boolean): Boolean
		fun isCurrent(): Boolean
	}
}
