package org.briarproject.briar.matrix

import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.SESSION_EXPIRED
import org.briarproject.briar.api.matrix.MatrixAuthSession.Snapshot
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.api.matrix.MatrixDeviceTrustState
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient.DiscoveryResult
import org.briarproject.briar.api.matrix.MatrixVerificationSessionHandle
import org.briarproject.briar.api.matrix.MatrixVerificationState
import org.briarproject.briar.matrix.MatrixLoginClient.RestoreResult
import java.util.concurrent.atomic.AtomicBoolean

/** Account profile writes of a signed-in login client. */
interface MatrixProfileClient {
	fun prepareDisplayNameChange(name: String): (() -> Boolean)?
	fun prepareKeyRecovery(recoveryKey: String): (() -> Boolean)?
}

/**
 * Matrix password-auth state machine. When [storeConfigurationProvider] supplies a
 * [MatrixStoreConfiguration], a successful login persists to that store's directory so
 * [start] on a fresh instance resumes without re-authenticating; logout invalidates it.
 * `close()` is process/session teardown only and never touches the persisted store.
 * Reopening a retired native store requires a cold process; native work may outlive close.
 */
class MatrixAuthSessionImpl(
	private val discoveryClient: MatrixHomeserverDiscoveryClient,
	private val loginClient: MatrixLoginClient,
	private val storeConfigurationProvider: MatrixStoreConfigurationProvider? = null,
) : MatrixAuthSession {

	private var snapshot = CLOSED_SNAPSHOT

	// Keep the previous identity across failed logins and homeserver changes.
	private var expiredUserId: String? = null
	private var isClosed = false
	private var sessionGeneration = 0L

	/**
	 * Set lock-free from the login client's expiry callback (which may hold the client's
	 * own monitor) and folded into [snapshot] on the next read, avoiding lock-order inversion.
	 */
	private val pendingExpiry = AtomicBoolean(false)

	init {
		loginClient.setOnSessionExpiredListener(::expireSession)
	}

	@Synchronized
	override fun getSnapshot(): Snapshot {
		if (snapshot.authState == MatrixAuthState.READY && pendingExpiry.getAndSet(false)) {
			sessionGeneration++
			expiredUserId = snapshot.userId
			snapshot = Snapshot(MatrixAuthState.RECOVERABLE_ERROR, SESSION_EXPIRED, snapshot.homeserverUrl)
		}
		return snapshot
	}

	@Synchronized
	override fun start() {
		if (isClosed) return
		if (snapshot.authState != MatrixAuthState.CLOSED) return
		pendingExpiry.set(false)
		val storeConfiguration = storeConfigurationProvider?.getStoreConfiguration()
		snapshot = if (storeConfiguration == null) {
			HOMESERVER_SNAPSHOT
		} else {
			when (val result = loginClient.restore(storeConfiguration)) {
				is RestoreResult.Restored -> Snapshot(
					MatrixAuthState.READY,
					NONE,
					result.homeserverUrl,
					loginClient.currentUserId(),
				)
				is RestoreResult.NotFound -> HOMESERVER_SNAPSHOT
				is RestoreResult.Failed -> Snapshot(
					MatrixAuthState.RECOVERABLE_ERROR,
					result.detail,
					result.homeserverUrl ?: snapshot.homeserverUrl,
					retryAfterMs = result.retryAfterMs,
				)
			}
		}
		if (snapshot.authState == MatrixAuthState.READY) {
			sessionGeneration++
			snapshot.userId?.let { storeConfigurationProvider?.updateAccountMarker(it) }
		}
	}

	@Synchronized
	override fun submitHomeserver(homeserverUrl: String) {
		val current = getSnapshot()
		val canSubmit = current.authState == MatrixAuthState.HOMESERVER_ENTRY ||
			(current.authState == MatrixAuthState.RECOVERABLE_ERROR && current.homeserverUrl == null)
		if (!canSubmit) return
		snapshot = when (val result = discoveryClient.discover(homeserverUrl)) {
			is DiscoveryResult.Resolved -> Snapshot(
				MatrixAuthState.CREDENTIAL_ENTRY,
				NONE,
				result.homeserverUrl,
			)
			is DiscoveryResult.Failed -> Snapshot(MatrixAuthState.RECOVERABLE_ERROR, result.errorDetail)
		}
	}

	@Synchronized
	override fun submitCredentials(username: String, password: String) {
		val current = getSnapshot()
		val homeserverUrl = current.homeserverUrl ?: return
		if (current.authState != MatrixAuthState.CREDENTIAL_ENTRY &&
			current.authState != MatrixAuthState.RECOVERABLE_ERROR
		) {
			return
		}
		pendingExpiry.set(false)
		val previousStore = storeConfigurationProvider?.getStoreConfiguration()
		val storeConfiguration = storeConfigurationProvider?.newStoreConfiguration()
		val result = loginClient.login(homeserverUrl, username, password, storeConfiguration)
		snapshot = if (result == NONE) {
			sessionGeneration++
			val userId = loginClient.currentUserId()
			val changed = userId?.let { storeConfigurationProvider?.updateAccountMarker(it) }
			val replaced = changed == true || (expiredUserId != null && expiredUserId != userId)
			expiredUserId = null
			Snapshot(MatrixAuthState.READY, NONE, homeserverUrl, userId, replacedExpiredAccount = replaced)
		} else {
			if (result == MatrixAuthSession.RecoverableErrorDetail.RATE_LIMITED) {
				storeConfigurationProvider?.restoreStoreSelection(previousStore)
			} else {
				storeConfigurationProvider?.invalidateStore()
			}
			Snapshot(
				MatrixAuthState.RECOVERABLE_ERROR,
				result,
				homeserverUrl,
				retryAfterMs = loginClient.loginRetryAfterMs(),
			)
		}
	}

	@Synchronized
	override fun changeHomeserver() {
		val current = getSnapshot()
		val onCredentialStep = current.authState == MatrixAuthState.CREDENTIAL_ENTRY ||
			(current.authState == MatrixAuthState.RECOVERABLE_ERROR && current.homeserverUrl != null)
		if (onCredentialStep) snapshot = HOMESERVER_SNAPSHOT
	}

	@Synchronized
	override fun prepareJoinRoom(identifier: String): (() -> Boolean)? {
		if (getSnapshot().authState != MatrixAuthState.READY) return null
		val join = (loginClient as? MatrixRoomSnapshotClient)?.prepareJoinRoom(identifier) ?: return null
		val generation = sessionGeneration
		return { if (isCurrentSession(generation)) join() else false }
	}

	@Synchronized
	override fun prepareDirectChat(userId: String): (() -> String?)? {
		if (getSnapshot().authState != MatrixAuthState.READY) return null
		val starter = (loginClient as? MatrixRoomSnapshotClient)?.prepareDirectChat(userId) ?: return null
		val generation = sessionGeneration
		return { if (isCurrentSession(generation) && starter.isCurrent()) starter.start() else null }
	}

	@Synchronized
	override fun prepareCreateGroup(name: String): (() -> String?)? {
		if (getSnapshot().authState != MatrixAuthState.READY) return null
		val creator = (loginClient as? MatrixRoomSnapshotClient)?.prepareCreateGroup(name) ?: return null
		val generation = sessionGeneration
		return { if (isCurrentSession(generation) && creator.isCurrent()) creator.start() else null }
	}

	@Synchronized
	override fun prepareDisplayNameChange(name: String): (() -> Boolean)? {
		if (getSnapshot().authState != MatrixAuthState.READY) return null
		val change = (loginClient as? MatrixProfileClient)?.prepareDisplayNameChange(name)
			?: return null
		val generation = sessionGeneration
		return { isCurrentSession(generation) && change() }
	}

	@Synchronized
	override fun prepareKeyRecovery(recoveryKey: String): (() -> Boolean)? {
		if (getSnapshot().authState != MatrixAuthState.READY) return null
		val recover = (loginClient as? MatrixProfileClient)?.prepareKeyRecovery(recoveryKey)
			?: return null
		val generation = sessionGeneration
		return { isCurrentSession(generation) && recover() && isCurrentSession(generation) }
	}

	@Synchronized
	private fun isCurrentSession(generation: Long): Boolean =
		getSnapshot().authState == MatrixAuthState.READY && sessionGeneration == generation

	@Synchronized
	override fun getDeviceTrustState(): MatrixDeviceTrustState {
		if (getSnapshot().authState != MatrixAuthState.READY) return MatrixDeviceTrustState.UNVERIFIED
		return (loginClient as? MatrixDeviceVerificationClient)?.getDeviceTrustState()
			?: MatrixDeviceTrustState.UNVERIFIED
	}

	@Synchronized
	override fun startDeviceVerification(
		listener: (MatrixVerificationState) -> Unit,
		timeoutMs: Long,
	): MatrixVerificationSessionHandle? {
		if (getSnapshot().authState != MatrixAuthState.READY) return null
		return (loginClient as? MatrixDeviceVerificationClient)?.startVerification(listener, timeoutMs)
	}

	@Synchronized
	override fun logout() {
		if (isClosed) return
		sessionGeneration++
		expiredUserId = null
		try {
			loginClient.logout()
		} finally {
			try {
				storeConfigurationProvider?.invalidateStore()
				storeConfigurationProvider?.updateAccountMarker(null)
			} finally {
				loginClient.close()
				snapshot = HOMESERVER_SNAPSHOT
			}
		}
	}

	/** Marks a READY session expired; homeserver URL is kept so reconnect skips discovery. */
	override fun expireSession() {
		pendingExpiry.set(true)
	}

	@Synchronized
	override fun close() {
		if (isClosed) return
		isClosed = true
		expiredUserId = null
		sessionGeneration++
		loginClient.close()
		snapshot = CLOSED_SNAPSHOT
	}

	private companion object {
		val HOMESERVER_SNAPSHOT = Snapshot(MatrixAuthState.HOMESERVER_ENTRY, NONE)
		val CLOSED_SNAPSHOT = Snapshot(MatrixAuthState.CLOSED, NONE)
	}
}
