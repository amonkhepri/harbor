package org.briarproject.briar.api.connector

/** Opt-in capability (MX-439): report a message to the account's own homeserver. */
interface ConnectorMessageReporter {
	enum class ReportResult { SENT, FAILED, SESSION_LOST }

	/** Binds to the current session; null when there is none. */
	fun prepareReport(threadId: String): PreparedReport?

	interface PreparedReport {
		fun isCurrent(): Boolean

		/** Blocking; never throws. Neither argument may be logged. */
		fun report(messageId: String, reason: String?): ReportResult
	}
}
