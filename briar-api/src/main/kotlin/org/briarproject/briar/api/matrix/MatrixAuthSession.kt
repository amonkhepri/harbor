package org.briarproject.briar.api.matrix

/**
 * Matrix's own login flow (homeserver entry -> credential entry ->
 * ready/error), distinct from Telegram's identifier/code/password steps.
 * No SSO/OIDC, QR login, or device verification: see
 * `docs/plans/mx004_m2_item3_scoping.md` for the out-of-scope boundary.
 */
interface MatrixAuthSession {
	data class Snapshot @JvmOverloads constructor(
		val authState: MatrixAuthState,
		val errorDetail: RecoverableErrorDetail,
		val homeserverUrl: String? = null,
		/**
		 * Matrix user ID of the signed-in account. Non-null only in
		 * [MatrixAuthState.READY]; deliberately omitted from [toString].
		 */
		val userId: String? = null,
		val retryAfterMs: Long? = null,
		/** This login replaced a different expired account. */
		val replacedExpiredAccount: Boolean = false,
	) {
		override fun toString(): String =
			"Snapshot(authState=$authState, errorDetail=$errorDetail, hasHomeserverUrl=${homeserverUrl != null})"
	}

	enum class RecoverableErrorDetail {
		NONE,
		INVALID_HOMESERVER,
		HOMESERVER_DISCOVERY_FAILED,
		INVALID_CREDENTIALS,
		LOGIN_FAILED,
		RATE_LIMITED,
		UNSUPPORTED_AUTH_STEP,
		DEVICE_KEYSTORE_UNAVAILABLE,
		PERSISTED_SESSION_IDENTITY_UNVERIFIED,
		SESSION_EXPIRED,
	}

	fun getSnapshot(): Snapshot
	fun start()
	fun submitHomeserver(homeserverUrl: String)
	fun submitCredentials(username: String, password: String)

	/** Returns from the credential step to homeserver entry without touching persisted stores. */
	fun changeHomeserver() {}

	/** Captures the current session before queued join work; failures never expose SDK text. */
	fun prepareJoinRoom(identifier: String): (() -> Boolean)? = null

	/** Captures the current session before queued direct chat creation; failures never expose SDK text. */
	fun prepareDirectChat(userId: String): (() -> String?)? = null

	fun prepareCreateGroup(name: String): (() -> String?)? = null

	/**
	 * Captures the current session before a queued account display name change. Blocking; true
	 * means the server accepted the name. Null if signed out or [name] is not acceptable.
	 */
	fun prepareDisplayNameChange(name: String): (() -> Boolean)? = null

	/** As above, for restoring encrypted history. The key must not be logged or stored. */
	fun prepareKeyRecovery(recoveryKey: String): (() -> Boolean)? = null

	fun getDeviceTrustState(): MatrixDeviceTrustState = MatrixDeviceTrustState.UNVERIFIED
	fun startDeviceVerification(
		listener: (MatrixVerificationState) -> Unit,
		timeoutMs: Long = 60_000L,
	): MatrixVerificationSessionHandle? = null

	fun logout()
	fun expireSession() {}
	fun close()

	companion object {
		const val MAX_DISPLAY_NAME_LENGTH = 100

		/** Trimmed [raw], or null if blank, longer than the bound or not a single line. */
		fun normalizeDisplayName(raw: String): String? = raw.trim().takeIf { name ->
			name.isNotEmpty() &&
				name.codePointCount(0, name.length) <= MAX_DISPLAY_NAME_LENGTH &&
				name.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }
		}
	}
}
