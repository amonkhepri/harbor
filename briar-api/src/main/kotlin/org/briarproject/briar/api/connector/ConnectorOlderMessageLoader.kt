package org.briarproject.briar.api.connector

/** Optional capability to request one older page. Messages are oldest-first. */
interface ConnectorOlderMessageLoader {
	fun loadOlderMessages(threadId: String, limit: Int): ConnectorOlderMessageReadResult
}

sealed class ConnectorOlderMessageReadResult {
	data class Success(val messages: List<ConnectorMessage>, val reachedStart: Boolean) :
		ConnectorOlderMessageReadResult()

	object LoadFailed : ConnectorOlderMessageReadResult()
	object SessionExpired : ConnectorOlderMessageReadResult()
}
