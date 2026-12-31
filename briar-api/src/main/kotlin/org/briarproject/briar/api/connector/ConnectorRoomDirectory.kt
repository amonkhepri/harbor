package org.briarproject.briar.api.connector

/** Optional capability: an explicit, bounded search of the public room directory. */
interface ConnectorRoomDirectory {
	/** Binds a search to the current session; null if there is none. */
	fun prepareDirectorySearch(): PreparedSearch?

	interface PreparedSearch {
		fun isCurrent(): Boolean

		/**
		 * Returns the first page only, at most [limit] rooms; null on failure or session loss.
		 * Blocks on the network. The [query] must never be logged.
		 */
		fun search(query: String, limit: Int): List<Entry>?
	}

	/** One listed room. All text is chosen by strangers and must be treated as hostile. */
	data class Entry(
		val roomId: String,
		val alias: String?,
		val name: String?,
		val topic: String?,
		val memberCount: Long,
	)
}
