package org.briarproject.briar.api.connector

/** Opt-in capability to mark a joined room as a favourite, or remove that mark. */
interface ConnectorRoomFavouriter {
	/** A blocking write bound to the current session, or null if unavailable. */
	fun prepareFavourite(threadId: String): ((Boolean) -> Boolean)?
}
