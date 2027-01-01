package org.briarproject.briar.api.connector

/** Opt-in write capability (MX-485): a connector that can vote in a single-choice poll. */
interface ConnectorPollResponder {
	/** Replaces any earlier vote. Returns false, never throwing, when the provider call fails. */
	fun sendPollResponse(threadId: String, messageId: String, answerId: String): Boolean
}
