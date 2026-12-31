package org.briarproject.briar.api.connector

interface ConnectorRoomRenamer {
	fun prepareRoomRename(threadId: String): PreparedRename?

	interface PreparedRename {
		fun isCurrent(): Boolean

		/** Blocking. Stored name, "" if unset; null unless joined and known not to be direct. */
		fun currentName(): String?

		fun rename(name: String): RenameResult
	}

	enum class RenameResult { RENAMED, FORBIDDEN, OFFLINE, SESSION_LOST, FAILED }

	companion object {
		const val MAX_NAME_BYTES = 255
		private val VISIBLE = Regex("[^\\p{Z}\\p{Cc}\\p{Cf}\\p{Cs}]")

		fun normalizeName(raw: String): String? = raw.trim().takeIf { name ->
			VISIBLE.containsMatchIn(name) &&
				name.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES &&
				name.none { Character.isISOControl(it) || it == '\u2028' || it == '\u2029' }
		}
	}
}
