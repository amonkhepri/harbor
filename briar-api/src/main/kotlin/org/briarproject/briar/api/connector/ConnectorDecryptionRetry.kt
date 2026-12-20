package org.briarproject.briar.api.connector

/** Retries SDK decryption with keys already available; never requests key sharing. */
interface ConnectorDecryptionRetry {
	fun retryDecryption(threadId: String, sessionId: String): Boolean
}
