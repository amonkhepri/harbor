package org.briarproject.briar.api.connector

interface ReadOnlyConnector {
	val source: ConnectorSource

	fun isEnabled(): Boolean

	fun isAuthorized(): Boolean

	fun getRecentThreads(limit: Int): List<ConnectorThread>

	/** Unread count for one thread, or null when unavailable. */
	fun getThreadUnreadCount(threadId: String): Int? = null

	/** Optional metadata lookup without loading other threads' timelines. */
	fun getThreadTopic(threadId: String): String? = null

	/** Canonical public alias for one thread, when available. */
	fun getThreadCanonicalAlias(threadId: String): String? = null

	/** Optional end-to-end encryption lookup for one thread; null when unknown or unsupported. */
	fun getThreadEncryption(threadId: String): Boolean? = null

	/** Joined member count for a group thread, or null when unavailable. */
	fun getThreadMemberCount(threadId: String): Int? = null

	fun getRecentMessageReadResult(threadId: String, limit: Int): ConnectorMessageReadResult

	fun isSessionExpired(): Boolean = false
}
