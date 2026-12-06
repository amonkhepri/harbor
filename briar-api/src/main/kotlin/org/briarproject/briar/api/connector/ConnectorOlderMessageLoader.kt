package org.briarproject.briar.api.connector

/** Requests messages before the oldest displayed message ID, oldest-first. */
interface ConnectorOlderMessageLoader {
	fun loadOlderMessages(
		threadId: String,
		beforeMessageId: String,
		limit: Int,
	): ConnectorOlderMessageReadResult
}

sealed class ConnectorOlderMessageReadResult {
	data class Success(val messages: List<ConnectorMessage>, val reachedStart: Boolean) :
		ConnectorOlderMessageReadResult()

	object LoadFailed : ConnectorOlderMessageReadResult()
	object SessionExpired : ConnectorOlderMessageReadResult()
}
