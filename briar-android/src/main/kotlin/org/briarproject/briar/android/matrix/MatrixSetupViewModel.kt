package org.briarproject.briar.android.matrix

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.android.contact.MatrixPostedNotifications
import org.briarproject.briar.api.connector.ConnectorReadMarker.PreparedMarkAllRead
import org.briarproject.briar.api.connector.ConnectorRoomDirectory
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.api.matrix.MatrixDeviceTrustState
import org.briarproject.briar.api.matrix.MatrixVerificationSessionHandle
import org.briarproject.briar.api.matrix.MatrixVerificationState
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import java.util.logging.Logger

internal enum class MatrixSetupStep { HOMESERVER, CREDENTIALS, READY, UNAVAILABLE }

internal fun setupStep(snapshot: MatrixAuthSession.Snapshot): MatrixSetupStep =
	when (snapshot.authState) {
		MatrixAuthState.READY -> MatrixSetupStep.READY
		MatrixAuthState.HOMESERVER_ENTRY -> MatrixSetupStep.HOMESERVER
		MatrixAuthState.CREDENTIAL_ENTRY -> MatrixSetupStep.CREDENTIALS
		MatrixAuthState.RECOVERABLE_ERROR ->
			if (snapshot.homeserverUrl == null) {
				MatrixSetupStep.HOMESERVER
			} else {
				MatrixSetupStep.CREDENTIALS
			}
		MatrixAuthState.CLOSED -> MatrixSetupStep.UNAVAILABLE
	}

internal fun connectedHomeserverUrl(snapshot: MatrixAuthSession.Snapshot?): String? =
	snapshot?.takeIf { setupStep(it) == MatrixSetupStep.READY }
		?.homeserverUrl?.takeIf { it.isNotBlank() }

/** The account ID to show, only on the READY step; null hides the "Signed in as" line. */
internal fun signedInUserId(snapshot: MatrixAuthSession.Snapshot?): String? =
	snapshot?.takeIf { setupStep(it) == MatrixSetupStep.READY }?.userId?.takeIf { it.isNotBlank() }

/** The last submitted directory search. [rooms] is null while searching or after a failure. */
internal data class MatrixDirectoryState(
	val query: String = "",
	val searching: Boolean = false,
	val rooms: List<ConnectorRoomDirectory.Entry>? = null,
)

internal data class MatrixSetupState(
	val snapshot: MatrixAuthSession.Snapshot? = null,
	val busy: Boolean = false,
	val actionFailed: Boolean = false,
	val directChatFailed: Boolean = false,
	val groupFailed: Boolean = false,
	val logoutFailed: Boolean = false,
	val started: Boolean = false,
	val roomJoined: Boolean = false,
	val openedRoomId: String? = null,
	val displayNameChanged: Boolean? = null,
	val keysRecovered: Boolean? = null,
	val markingAllRead: Boolean = false,
	val markedAllRead: Boolean? = null,
	val deviceTrustState: MatrixDeviceTrustState = MatrixDeviceTrustState.UNVERIFIED,
	val verificationState: MatrixVerificationState = MatrixVerificationState.Idle,
)

internal class MatrixSetupViewModel(
	private val session: MatrixAuthSession,
	private val executor: Executor,
	private val enabled: Boolean,
	private val mainExecutor: Executor = Executor { command ->
		androidx.arch.core.executor.ArchTaskExecutor.getInstance().postToMainThread(command)
	},
	private val onSignOut: () -> Unit = {},
	private val prepareMarkAllRead: () -> PreparedMarkAllRead? = { null },
	private val prepareDirectorySearch: () -> ConnectorRoomDirectory.PreparedSearch? = { null },
	private val searchExecutor: Executor = executor,
	private val appContext: android.content.Context? = null,
) : ViewModel() {
	private val mutableState = MutableLiveData(MatrixSetupState())
	val state: LiveData<MatrixSetupState> = mutableState
	private val mutableDirectory = MutableLiveData(MatrixDirectoryState())
	val directory: LiveData<MatrixDirectoryState> = mutableDirectory
	private val directoryAttempt = AtomicLong(0)

	@Volatile
	private var verificationHandle: MatrixVerificationSessionHandle? = null
	private val verificationAttempt = AtomicLong(0)

	fun start() {
		if (!enabled || state.value?.started == true) return
		runAction(startingSession = true) { session.start() }
	}

	fun submitHomeserver(homeserver: String) {
		if (currentStep() != MatrixSetupStep.HOMESERVER) return
		runAction { session.submitHomeserver(homeserver.trim()) }
	}

	fun submitCredentials(username: String, password: String) {
		if (currentStep() != MatrixSetupStep.CREDENTIALS) return
		// Credentials live only in this in-flight action, never in observable or saved state.
		runAction(signingIn = true) { session.submitCredentials(username.trim(), password) }
	}

	fun changeHomeserver() {
		if (currentStep() != MatrixSetupStep.CREDENTIALS) return
		runAction { session.changeHomeserver() }
	}

	fun joinRoom(identifier: String) {
		if (!enabled || state.value?.busy == true || currentStep() != MatrixSetupStep.READY) return
		val trimmed = identifier.trim()
		if (trimmed.startsWith("@")) {
			val directChat = try {
				session.prepareDirectChat(trimmed)
			} catch (e: RuntimeException) {
				logFailure(MatrixSetupStep.READY.name, e)
				null
			}
			if (directChat == null) {
				val previous = state.value ?: MatrixSetupState()
				mutableState.value = failureState(previous, directChatFailed = true)
				return
			}
			var createdRoomId: String? = null
			runAction(joiningRoom = false, openingRoomId = { createdRoomId }) {
				val roomId = directChat.invoke()
				checkNotNull(roomId)
				createdRoomId = roomId
			}
			return
		}
		val join = try {
			session.prepareJoinRoom(trimmed)
		} catch (e: RuntimeException) {
			logFailure(MatrixSetupStep.READY.name, e)
			mutableState.value = failureState(state.value ?: MatrixSetupState())
			return
		}
		runAction(joiningRoom = true) { check(join?.invoke() == true) }
	}

	/** Apart from [state] and its serial [executor]: a slow search must not delay anything. */
	fun searchDirectory(query: String) {
		val trimmed = query.trim()
		val ready = state.value?.busy != true && currentStep() == MatrixSetupStep.READY
		if (!enabled || trimmed.isEmpty() || !ready) return
		val attempt = directoryAttempt.incrementAndGet()
		val prepared = runCatching { prepareDirectorySearch() }.getOrNull()
		mutableDirectory.value = MatrixDirectoryState(trimmed, searching = true)
		try {
			searchExecutor.execute {
				if (directoryAttempt.get() != attempt) return@execute
				// Failures are not logged: they may repeat the query.
				val rooms = runCatching { prepared?.search(trimmed, DIRECTORY_LIMIT) }.getOrNull()
				val snapshot = runCatching { session.getSnapshot() }.getOrNull()
				mainExecutor.execute {
					if (directoryAttempt.get() != attempt) return@execute
					mutableDirectory.value = MatrixDirectoryState(trimmed, rooms = rooms)
					// A search that found the session gone must leave the signed-in screen.
					if (snapshot != null && setupStep(snapshot) != MatrixSetupStep.READY) {
						mutableState.value = state.value?.copy(snapshot = snapshot)
					}
				}
			}
		} catch (_: RuntimeException) {
			mutableDirectory.value = MatrixDirectoryState(trimmed)
		}
	}

	fun clearDirectorySearch() {
		directoryAttempt.incrementAndGet()
		val none = MatrixDirectoryState()
		if (directory.value != none) mutableDirectory.value = none
	}

	fun createGroup(name: String) {
		if (!enabled || state.value?.busy == true || currentStep() != MatrixSetupStep.READY) return
		val create = runCatching { session.prepareCreateGroup(name) }.getOrNull()
		var createdRoomId: String? = null
		runAction(creatingGroup = true, openingRoomId = { createdRoomId }) {
			createdRoomId = checkNotNull(create?.invoke())
		}
	}

	fun changeDisplayName(name: String) {
		if (!enabled || state.value?.busy == true || currentStep() != MatrixSetupStep.READY) return
		val change = runCatching { session.prepareDisplayNameChange(name) }.getOrNull()
		var changed = false
		// A refused change is not thrown, so the snapshot is re-read and shows an expired session.
		runAction(displayName = { changed }) { changed = change?.invoke() == true }
	}

	fun recoverKeys(recoveryKey: String) {
		if (!enabled || state.value?.busy == true || currentStep() != MatrixSetupStep.READY) return
		// The key lives only in this prepared call, never in observable or saved state.
		val recover = runCatching { session.prepareKeyRecovery(recoveryKey) }.getOrNull()
		var recovered = false
		runAction(keyRecovery = { recovered }) { recovered = recover?.invoke() == true }
	}

	fun markAllRead() {
		if (!enabled || state.value?.busy == true || currentStep() != MatrixSetupStep.READY) return
		val prepared = runCatching { prepareMarkAllRead() }.getOrNull()
		var marked = false
		runAction(markAllRead = { marked }) {
			marked = prepared?.markAllRead { roomId ->
				// On the main thread, so it cannot interleave with a pending alert post.
				mainExecutor.execute { MatrixPostedNotifications.cancel(roomId) }
			} == true
		}
	}

	fun clearOpenedRoom() {
		val current = mutableState.value ?: return
		if (current.openedRoomId != null) {
			mutableState.value = current.copy(openedRoomId = null)
		}
	}

	fun startVerification(timeoutMs: Long = 60_000L) {
		if (!enabled || currentStep() != MatrixSetupStep.READY) return
		val attempt = verificationAttempt.incrementAndGet()
		try {
			executor.execute {
				try {
					if (verificationAttempt.get() != attempt) return@execute
					val previousHandle = verificationHandle
					verificationHandle = null
					try {
						previousHandle?.cancel()
					} catch (_: Exception) {
						// Stale verification cleanup is best effort.
					}
					val trust = session.getDeviceTrustState()
					mainExecutor.execute {
						if (verificationAttempt.get() == attempt) {
							val current = mutableState.value ?: MatrixSetupState()
							mutableState.value = current.copy(
								verificationState = MatrixVerificationState.Requesting,
								deviceTrustState = trust,
							)
						}
					}
					val handle = session.startDeviceVerification({ vState ->
						if (verificationAttempt.get() != attempt) return@startDeviceVerification
						val t = try {
							session.getDeviceTrustState()
						} catch (_: Exception) {
							postVerificationFailure(attempt)
							return@startDeviceVerification
						}
						mainExecutor.execute {
							if (verificationAttempt.get() == attempt) {
								val cur = mutableState.value ?: MatrixSetupState()
								mutableState.value = cur.copy(
									verificationState = vState,
									deviceTrustState = t,
								)
							}
						}
					}, timeoutMs)
					if (verificationAttempt.get() != attempt) {
						handle?.cancel()
						return@execute
					}
					verificationHandle = handle
					if (handle == null) {
						val t = session.getDeviceTrustState()
						mainExecutor.execute {
							if (verificationAttempt.get() == attempt) {
								val cur = mutableState.value ?: MatrixSetupState()
								mutableState.value = cur.copy(
									verificationState = MatrixVerificationState.Failed,
									deviceTrustState = t,
								)
							}
						}
					}
				} catch (_: Exception) {
					postVerificationFailure(attempt)
				}
			}
		} catch (_: RuntimeException) {
			if (verificationAttempt.get() == attempt) {
				val current = mutableState.value ?: MatrixSetupState()
				mutableState.value = current.copy(verificationState = MatrixVerificationState.Failed)
			}
		}
	}

	private fun postVerificationFailure(attempt: Long) {
		mainExecutor.execute {
			if (verificationAttempt.get() == attempt) {
				val current = mutableState.value ?: MatrixSetupState()
				mutableState.value = current.copy(verificationState = MatrixVerificationState.Failed)
			}
		}
	}

	fun confirmVerification() {
		val current = state.value?.verificationState
		if (current !is MatrixVerificationState.Comparing || current.emojis.isEmpty()) {
			return
		}
		try {
			verificationHandle?.confirm()
		} catch (_: RuntimeException) {
			verificationAttempt.incrementAndGet()
			verificationHandle = null
			val latest = mutableState.value ?: MatrixSetupState()
			mutableState.value = latest.copy(verificationState = MatrixVerificationState.Failed)
		}
	}

	fun declineVerification() {
		val attempt = verificationAttempt.incrementAndGet()
		val handle = verificationHandle
		verificationHandle = null
		val current = mutableState.value ?: MatrixSetupState()
		mutableState.value = current.copy(
			verificationState = MatrixVerificationState.Failed,
		)
		try {
			executor.execute {
				try {
					handle?.decline()
					val trust = session.getDeviceTrustState()
					mainExecutor.execute {
						if (verificationAttempt.get() == attempt) {
							val cur = mutableState.value ?: MatrixSetupState()
							mutableState.value = cur.copy(
								deviceTrustState = trust,
							)
						}
					}
				} catch (_: Exception) {
					// The terminal state is already visible; cleanup is best effort.
				}
			}
		} catch (_: RuntimeException) {
			// The terminal state is already visible if the executor rejects cleanup.
		}
	}

	fun cancelVerification() {
		val attempt = verificationAttempt.incrementAndGet()
		val handle = verificationHandle
		verificationHandle = null
		val current = mutableState.value ?: MatrixSetupState()
		mutableState.value = current.copy(
			verificationState = MatrixVerificationState.Cancelled,
		)
		try {
			executor.execute {
				try {
					handle?.cancel()
					val trust = session.getDeviceTrustState()
					mainExecutor.execute {
						if (verificationAttempt.get() == attempt) {
							val cur = mutableState.value ?: MatrixSetupState()
							mutableState.value = cur.copy(
								deviceTrustState = trust,
							)
						}
					}
				} catch (_: Exception) {
					// The terminal state is already visible; cleanup is best effort.
				}
			}
		} catch (_: RuntimeException) {
			// The terminal state is already visible if the executor rejects cleanup.
		}
	}

	fun logout(confirmed: Boolean) {
		if (!confirmed || currentStep() != MatrixSetupStep.READY) return
		clearDirectorySearch()
		verificationAttempt.incrementAndGet()
		val handle = verificationHandle
		verificationHandle = null
		runAction(reconcileLogoutFailure = true) {
			var loggedOut = false
			try {
				handle?.cancel()
				session.logout()
				loggedOut = true
			} finally {
				clearAccountData(cancelAlerts = loggedOut)
			}
		}
	}

	private fun clearAccountData(cancelAlerts: Boolean = true) {
		ConnectorDraftStore.clearSource(ConnectorSources.MATRIX_ID, appContext)
		// On the main thread, so it cannot interleave with a pending alert post.
		if (cancelAlerts) mainExecutor.execute { MatrixPostedNotifications.cancelAll() }
		onSignOut()
	}

	public override fun onCleared() {
		directoryAttempt.incrementAndGet()
		verificationAttempt.incrementAndGet()
		verificationHandle?.cancel()
		verificationHandle = null
		super.onCleared()
	}

	private fun currentStep(): MatrixSetupStep? = state.value?.snapshot?.let(::setupStep)

	private fun runAction(
		reconcileLogoutFailure: Boolean = false,
		startingSession: Boolean = false,
		signingIn: Boolean = false,
		joiningRoom: Boolean = false,
		openingRoomId: (() -> String?)? = null,
		creatingGroup: Boolean = false,
		displayName: (() -> Boolean)? = null,
		markAllRead: (() -> Boolean)? = null,
		keyRecovery: (() -> Boolean)? = null,
		action: () -> Unit,
	) {
		if (!enabled || state.value?.busy == true) return
		val previous = state.value ?: MatrixSetupState()
		// A fixed category naming where the action began; never derived from user input.
		val step = previous.snapshot?.takeUnless { startingSession }?.let(::setupStep)?.name
			?: "START"
		mutableState.value =
			previous.copy(
				busy = true,
				actionFailed = false,
				directChatFailed = false,
				logoutFailed = false,
				roomJoined = false,
				groupFailed = false,
				openedRoomId = null,
				displayNameChanged = null,
				keysRecovered = null,
				markingAllRead = markAllRead != null,
				markedAllRead = null,
			)
		try {
			executor.execute {
				val result = try {
					action()
					val current = mutableState.value ?: previous
					val trust = try {
						session.getDeviceTrustState()
					} catch (_: Exception) {
						null
					}
					val snapshot = session.getSnapshot()
					if (snapshot.errorDetail != RecoverableErrorDetail.NONE) {
						LOG.warning("Matrix setup failed: step=$step detail=${snapshot.errorDetail}")
					}
					val ready = !reconcileLogoutFailure && setupStep(snapshot) == MatrixSetupStep.READY
					if (signingIn && ready && snapshot.replacedExpiredAccount) clearAccountData()
					val keepVerification = ready && previous.snapshot?.authState == MatrixAuthState.READY
					MatrixSetupState(
						snapshot,
						started = true,
						roomJoined = joiningRoom,
						openedRoomId = openingRoomId?.invoke(),
						displayNameChanged = displayName?.invoke(),
						markedAllRead = markAllRead?.invoke(),
						keysRecovered = keyRecovery?.invoke(),
						deviceTrustState = when {
							!ready -> MatrixDeviceTrustState.UNVERIFIED
							!keepVerification -> trust ?: MatrixDeviceTrustState.UNVERIFIED
							current.deviceTrustState == MatrixDeviceTrustState.VERIFIED ->
								MatrixDeviceTrustState.VERIFIED
							else -> trust ?: current.deviceTrustState
						},
						verificationState = if (keepVerification) {
							current.verificationState
						} else {
							MatrixVerificationState.Idle
						},
					)
				} catch (e: Exception) {
					// SDK exceptions may contain credentials or server responses, so only
					// class names are logged.
					logFailure(step, e)
					// A failed start() must be retryable; a failed later action must not re-trigger start().
					val current = mutableState.value ?: previous
					val stillStarted = if (startingSession) false else current.started
					if (reconcileLogoutFailure) {
						val snapshot = try {
							session.getSnapshot()
						} catch (_: Exception) {
							// An unreadable session must not be presented as connected.
							null
						}
						val logoutFailState = MatrixSetupState(
							snapshot = snapshot,
							started = stillStarted,
							deviceTrustState = MatrixDeviceTrustState.UNVERIFIED,
							verificationState = MatrixVerificationState.Idle,
						)
						failureState(logoutFailState, directChatFailed = openingRoomId != null)
							.copy(logoutFailed = true)
					} else {
						failureState(
							current.copy(started = stillStarted),
							directChatFailed = openingRoomId != null,
						).copy(
							groupFailed = creatingGroup,
							displayNameChanged = displayName?.let { false },
							markedAllRead = markAllRead?.let { false },
							keysRecovered = keyRecovery?.let { false },
						)
					}
				}
				mutableState.postValue(result)
			}
		} catch (e: RuntimeException) {
			logFailure(step, e)
			val current = mutableState.value ?: previous
			val stillStarted = if (startingSession) false else current.started
			val stateToFail = if (reconcileLogoutFailure) {
				MatrixSetupState(
					snapshot = current.snapshot,
					started = stillStarted,
					deviceTrustState = MatrixDeviceTrustState.UNVERIFIED,
					verificationState = MatrixVerificationState.Idle,
				)
			} else {
				current.copy(started = stillStarted)
			}
			mutableState.value = failureState(
				stateToFail,
				directChatFailed = openingRoomId != null,
			).copy(
				logoutFailed = reconcileLogoutFailure,
				groupFailed = creatingGroup,
				displayNameChanged = displayName?.let { false },
				markedAllRead = markAllRead?.let { false },
				keysRecovered = keyRecovery?.let { false },
			)
		}
	}

	/** Never pass the throwable or its message to the logger: both may carry secrets. */
	private fun logFailure(step: String, failure: Throwable) {
		val cause = failure.cause?.javaClass?.name ?: "none"
		LOG.warning(
			"Matrix setup failed: step=$step error=${failure.javaClass.name} cause=$cause",
		)
	}

	private fun failureState(previous: MatrixSetupState, directChatFailed: Boolean = false) =
		MatrixSetupState(
			snapshot = previous.snapshot ?: MatrixAuthSession.Snapshot(
				MatrixAuthState.CLOSED,
				RecoverableErrorDetail.NONE,
			),
			actionFailed = true,
			directChatFailed = directChatFailed,
			started = previous.started,
			deviceTrustState = previous.deviceTrustState,
			verificationState = previous.verificationState,
		)

	private companion object {
		const val DIRECTORY_LIMIT = 20
		val LOG: Logger = Logger.getLogger(MatrixSetupViewModel::class.java.name)
	}
}
