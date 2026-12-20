package org.briarproject.briar.discord

/** An offline reference store. A false result means removal could not be confirmed. */
interface DiscordReferenceStore {
	fun wipe(): Boolean
}

enum class DiscordRevocationState {
	ACTIVE,
	RECONSENT_REQUIRED,
	RECONSENT_REQUIRED_WIPE_FAILED,
}

/** In-memory coordinator for synthetic authorization responses, with no transport or storage. */
class DiscordRevocation(private val store: DiscordReferenceStore) {
	var state: DiscordRevocationState = DiscordRevocationState.ACTIVE
		private set

	/** Once re-consent is required, callers must not start another connector attempt. */
	val mayAttempt: Boolean
		get() = state == DiscordRevocationState.ACTIVE

	/** A revoked reference is wiped once; failures remain terminal and expose no store details. */
	fun onResponse(status: Int): DiscordRevocationState {
		if (!mayAttempt || status != 401 && status != 403) return state
		// Close the gate before calling the store, including when it throws or re-enters.
		state = DiscordRevocationState.RECONSENT_REQUIRED_WIPE_FAILED
		val wiped = try {
			store.wipe()
		} catch (_: Exception) {
			false
		}
		if (wiped) state = DiscordRevocationState.RECONSENT_REQUIRED
		return state
	}
}
