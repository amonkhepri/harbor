package org.briarproject.briar.api.connector

import org.briarproject.briar.api.connector.ConnectorRoomRenamer.RenameResult

interface ConnectorRoomTopicEditor {
	fun prepareTopicEdit(threadId: String): PreparedTopicEdit?

	interface PreparedTopicEdit {
		fun isCurrent(): Boolean

		/** Blocking. Stored topic, "" if unset; null unless joined and known not to be direct. */
		fun currentTopic(): String?

		/** Blocking. An empty topic clears it; [RenameResult.RENAMED] means saved. */
		fun setTopic(topic: String): RenameResult
	}

	companion object {
		const val MAX_TOPIC_BYTES = 4096

		fun normalizeTopic(raw: String): String? = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
			.takeIf { it.toByteArray(Charsets.UTF_8).size <= MAX_TOPIC_BYTES }
	}
}
