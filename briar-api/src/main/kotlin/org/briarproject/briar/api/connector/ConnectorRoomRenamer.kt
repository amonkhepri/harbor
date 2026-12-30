package org.briarproject.briar.api.connector

/** Opt-in renaming of a group room, bound to the active session. */
interface ConnectorRoomRenamer {
	fun prepareRoomRename(threadId: String): PreparedRename?

	interface PreparedRename {
		fun isCurrent(): Boolean

		/** Blocking. True only for a joined room that is known not to be a direct chat. */
		fun isAvailable(): Boolean

		fun rename(name: String): RenameResult
	}

	enum class RenameResult { RENAMED, FORBIDDEN, OFFLINE, SESSION_LOST, FAILED }

	companion object {
		const val MAX_NAME_BYTES = 255

		fun normalizeName(raw: String): String? = raw.trim().takeIf { name ->
			name.isNotEmpty() &&
				name.toByteArray(Charsets.UTF_8).size <= MAX_NAME_BYTES &&
				name.none { Character.isISOControl(it) || it == '\u2028' || it == '\u2029' }
		}
	}
}
