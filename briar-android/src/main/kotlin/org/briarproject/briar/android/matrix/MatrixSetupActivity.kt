package org.briarproject.briar.android.matrix

import android.app.Activity
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.text.Editable
import android.text.TextWatcher
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.TextView.OnEditorActionListener
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import org.briarproject.bramble.PoliteExecutor
import org.briarproject.bramble.api.lifecycle.IoExecutor
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.TestingConstants.PREVENT_SCREENSHOTS
import org.briarproject.briar.android.activity.ActivityComponent
import org.briarproject.briar.android.activity.BriarActivity
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.android.connector.ConnectorRoomShortcut
import org.briarproject.briar.api.connector.ConnectorReadMarker
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorRoomDirectory
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixDeviceTrustState
import org.briarproject.briar.api.matrix.MatrixVerificationState
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.Executor
import javax.inject.Inject

class MatrixSetupActivity : BriarActivity() {
	companion object {
		internal const val EXTRA_DIRECT_CHAT_USER_ID = "directChatUserId"

		private const val EXTRA_ROOM_IDENTIFIER = "roomIdentifier"

		/** Opens setup with a room or user [identifier] typed in, without acting on it. */
		internal fun identifierIntent(context: Context, identifier: String): Intent =
			Intent(context, MatrixSetupActivity::class.java)
				.putExtra(EXTRA_ROOM_IDENTIFIER, identifier)

		/** Opens setup with [userId] typed in; joining still takes a tap and a confirmation. */
		internal fun directChatIntent(context: Context, userId: String): Intent =
			Intent(context, MatrixSetupActivity::class.java)
				.putExtra(EXTRA_DIRECT_CHAT_USER_ID, userId)
	}

	@Inject lateinit var matrixAuthSession: MatrixAuthSession

	@Inject lateinit var connectorRegistry: ConnectorRegistry

	@Inject @IoExecutor
	lateinit var ioExecutor: Executor

	private lateinit var model: MatrixSetupViewModel
	private lateinit var homeserver: EditText
	private lateinit var signInHomeserver: TextView
	private lateinit var username: EditText
	private lateinit var password: EditText
	private lateinit var showPassword: CheckBox
	private lateinit var submit: Button
	private lateinit var changeHomeserver: Button
	private lateinit var status: TextView
	private lateinit var account: TextView
	private lateinit var copyId: Button
	private lateinit var shareLink: Button
	private lateinit var connectedHomeserver: TextView
	private lateinit var copyHomeserver: Button
	private lateinit var signOut: Button
	private lateinit var markAllRead: Button
	private lateinit var displayName: EditText
	private lateinit var changeDisplayName: Button
	private lateinit var roomIdentifier: EditText
	private lateinit var joinRoom: Button
	private lateinit var directoryQuery: EditText
	private lateinit var directorySearch: Button
	private lateinit var directoryStatus: TextView
	private lateinit var directoryResults: LinearLayout
	private lateinit var groupName: EditText
	private lateinit var createGroup: Button
	private lateinit var deviceTrust: TextView
	private lateinit var recoveryUnavailable: TextView
	private lateinit var recoveryKey: EditText
	private lateinit var recoverKeys: Button
	private lateinit var verifyDevice: Button
	private lateinit var verificationData: TextView
	private lateinit var verificationActions: View
	private lateinit var confirmVerification: Button
	private lateinit var declineVerification: Button
	private lateinit var cancelVerification: Button

	override fun injectActivity(component: ActivityComponent) {
		component.inject(this)
	}

	override fun onCreate(savedInstanceState: Bundle?) {
		super.onCreate(savedInstanceState)
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			finish()
			return
		}
		// Not the activity: the model outlives it across configuration changes.
		val appContext = applicationContext
		val registry = connectorRegistry
		val setupModel = ViewModelProvider(
			this,
			object : ViewModelProvider.Factory {
				@Suppress("UNCHECKED_CAST")
				override fun <T : ViewModel> create(modelClass: Class<T>): T = MatrixSetupViewModel(
					matrixAuthSession,
					PoliteExecutor("MatrixAuth", ioExecutor, 1),
					BuildConfig.MATRIX_CONNECTOR_ENABLED,
					onSignOut = {
						ConnectorConversationActivity.clipboardDir(appContext.cacheDir).deleteRecursively()
						ConnectorRoomShortcut.disableAll(appContext)
					},
					prepareMarkAllRead = {
						val matrix = registry.connectors.firstOrNull { it.source == ConnectorSources.MATRIX }
						(matrix as? ConnectorReadMarker)?.prepareMarkAllRead()
					},
					prepareDirectorySearch = {
						val matrix = registry.connectors.firstOrNull { it.source == ConnectorSources.MATRIX }
						(matrix as? ConnectorRoomDirectory)?.prepareDirectorySearch()
					},
					searchExecutor = ioExecutor,
					appContext = appContext,
				) as T
			},
		)[MatrixSetupViewModel::class.java]
		bindSetupUi(setupModel)
		model.start()
	}

	internal fun bindSetupUi(setupModel: MatrixSetupViewModel) {
		model = setupModel
		setContentView(R.layout.activity_matrix_setup)
		homeserver = findViewById(R.id.matrixHomeserver)
		signInHomeserver = findViewById(R.id.matrixSignInHomeserver)
		username = findViewById(R.id.matrixUsername)
		password = findViewById(R.id.matrixPassword)
		showPassword = findViewById(R.id.matrixShowPassword)
		showPassword.setOnCheckedChangeListener { _, checked -> revealPassword(checked) }
		submit = findViewById(R.id.matrixSubmit)
		changeHomeserver = findViewById(R.id.matrixChangeHomeserver)
		changeHomeserver.setOnClickListener {
			if (model.state.value?.busy == true) return@setOnClickListener
			username.text.clear()
			password.text.clear()
			model.changeHomeserver()
		}
		status = findViewById(R.id.matrixStatus)
		account = findViewById(R.id.matrixAccount)
		copyId = findViewById(R.id.matrixCopyId)
		shareLink = findViewById(R.id.matrixShareLink)
		connectedHomeserver = findViewById(R.id.matrixConnectedHomeserver)
		copyHomeserver = findViewById(R.id.matrixCopyHomeserver)
		signOut = findViewById(R.id.matrixSignOut)
		markAllRead = findViewById(R.id.matrixMarkAllRead)
		markAllRead.setOnClickListener { showMarkAllReadConfirmation() }
		displayName = findViewById(R.id.matrixDisplayName)
		changeDisplayName = findViewById(R.id.matrixChangeDisplayName)
		changeDisplayName.setOnClickListener {
			val name = MatrixAuthSession.normalizeDisplayName(displayName.text.toString())
			if (name == null) {
				displayName.error = getString(
					R.string.matrix_display_name_invalid,
					MatrixAuthSession.MAX_DISPLAY_NAME_LENGTH,
				)
			} else {
				model.changeDisplayName(name)
			}
		}
		roomIdentifier = findViewById(R.id.matrixRoomIdentifier)
		roomIdentifier.addTextChangedListener(object : TextWatcher {
			override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
			override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
			override fun afterTextChanged(s: Editable?) {
				roomIdentifier.error = null
			}
		})
		intent?.getStringExtra(EXTRA_DIRECT_CHAT_USER_ID)
			?.takeIf(::isDirectChatUserId)
			?.let(roomIdentifier::setText)
		intent?.getStringExtra(EXTRA_ROOM_IDENTIFIER)
			?.takeIf { isRoomJoinDestination(it) || isDirectChatUserId(it) }
			?.let(roomIdentifier::setText)
		joinRoom = findViewById(R.id.matrixJoinRoom)
		joinRoom.setOnClickListener { handleJoinRoomClick() }
		directoryQuery = findViewById(R.id.matrixDirectoryQuery)
		directorySearch = findViewById(R.id.matrixDirectorySearch)
		directoryStatus = findViewById(R.id.matrixDirectoryStatus)
		directoryResults = findViewById(R.id.matrixDirectoryResults)
		// Not saved in instance state; the model carries the query across rotation.
		directoryQuery.setText(model.directory.value?.query.orEmpty())
		directorySearch.setOnClickListener {
			if (directoryQuery.text.isBlank()) {
				directoryQuery.error = getString(R.string.matrix_directory_query_required)
			} else {
				model.searchDirectory(directoryQuery.text.toString())
			}
		}
		groupName = findViewById(R.id.matrixGroupName)
		createGroup = findViewById(R.id.matrixCreateGroup)
		createGroup.setOnClickListener {
			val name = groupName.text.toString().trim()
			if (name.isEmpty()) {
				groupName.error = getString(R.string.matrix_group_name_required)
			} else {
				model.createGroup(name)
			}
		}
		deviceTrust = findViewById(R.id.matrixDeviceTrust)
		recoveryUnavailable = findViewById(R.id.matrixRecoveryUnavailable)
		recoveryKey = findViewById(R.id.matrixRecoveryKey)
		recoverKeys = findViewById(R.id.matrixRecoverKeys)
		recoverKeys.setOnClickListener {
			if (recoveryKey.text.isBlank()) {
				recoveryKey.error = getString(R.string.matrix_recovery_key_required)
			} else {
				val secret = recoveryKey.text.toString()
				recoveryKey.text.clear()
				model.recoverKeys(secret)
			}
		}
		verifyDevice = findViewById(R.id.matrixVerifyDevice)
		verificationData = findViewById(R.id.matrixVerificationData)
		verificationActions = findViewById(R.id.matrixVerificationActions)
		confirmVerification = findViewById(R.id.matrixConfirmVerification)
		declineVerification = findViewById(R.id.matrixDeclineVerification)
		cancelVerification = findViewById(R.id.matrixCancelVerification)
		verifyDevice.setOnClickListener { model.startVerification() }
		confirmVerification.setOnClickListener { model.confirmVerification() }
		declineVerification.setOnClickListener { model.declineVerification() }
		cancelVerification.setOnClickListener { model.cancelVerification() }
		model.state.observe(this, ::render)
		model.directory.observe(this, ::renderDirectory)
		submit.setOnClickListener {
			val snapshot = model.state.value?.snapshot ?: return@setOnClickListener
			when (setupStep(snapshot)) {
				MatrixSetupStep.HOMESERVER -> model.submitHomeserver(homeserver.text.toString())
				MatrixSetupStep.CREDENTIALS -> {
					showPassword.isChecked = false
					val secret = password.text.toString()
					password.text.clear()
					model.submitCredentials(username.text.toString(), secret)
				}
				else -> Unit
			}
		}
		fun clickFromKeyboard(button: Button) = OnEditorActionListener { _, actionId, _ ->
			val isSubmit = actionId == EditorInfo.IME_ACTION_GO ||
				actionId == EditorInfo.IME_ACTION_DONE
			if (isSubmit && button.visibility == View.VISIBLE && button.isEnabled) {
				button.performClick()
			}
			isSubmit
		}
		directoryQuery.setOnEditorActionListener { _, actionId, _ ->
			val isSearch = actionId == EditorInfo.IME_ACTION_SEARCH
			if (isSearch && directorySearch.isEnabled) directorySearch.performClick()
			isSearch
		}
		homeserver.setOnEditorActionListener(clickFromKeyboard(submit))
		password.setOnEditorActionListener(clickFromKeyboard(submit))
		roomIdentifier.setOnEditorActionListener(clickFromKeyboard(joinRoom))
		displayName.setOnEditorActionListener(clickFromKeyboard(changeDisplayName))
		recoveryKey.setOnEditorActionListener(clickFromKeyboard(recoverKeys))
		signOut.setOnClickListener {
			if (model.state.value?.busy == true) return@setOnClickListener
			MatrixSignOutDialogFragment().show(supportFragmentManager, MatrixSignOutDialogFragment.TAG)
		}
	}

	private fun revealPassword(reveal: Boolean) {
		val start = password.selectionStart
		val end = password.selectionEnd
		password.transformationMethod =
			if (reveal) null else PasswordTransformationMethod.getInstance()
		if (start >= 0 && end >= 0) password.setSelection(start, end)
	}

	private fun showMarkAllReadConfirmation() {
		if (model.state.value?.busy == true || supportFragmentManager.isStateSaved) return
		val tag = MatrixMarkAllReadDialogFragment.TAG
		if (supportFragmentManager.findFragmentByTag(tag) != null) return
		MatrixMarkAllReadDialogFragment().showNow(supportFragmentManager, tag)
	}

	internal fun confirmMarkAllRead() {
		if (::model.isInitialized) model.markAllRead()
	}

	private fun handleJoinRoomClick() {
		val current = model.state.value ?: return
		if (current.busy || current.snapshot?.let(::setupStep) != MatrixSetupStep.READY) return
		val entered = roomIdentifier.text.toString().trim()
		val trimmed = matrixUriIdentifier(entered) ?: matrixToIdentifier(entered) ?: entered
		val directChat = isDirectChatUserId(trimmed)
		if (!directChat && !isRoomJoinDestination(trimmed)) {
			roomIdentifier.error = getString(R.string.matrix_invalid_room_identifier)
			roomIdentifier.requestFocus()
			return
		}
		showJoinConfirmation(trimmed)
	}

	private fun showJoinConfirmation(destination: String) {
		if (isFinishing || isDestroyed || supportFragmentManager.isStateSaved) return
		if (supportFragmentManager.findFragmentByTag(MatrixJoinRoomDialogFragment.TAG) != null ||
			supportFragmentManager.findFragmentByTag(MatrixDirectChatDialogFragment.TAG) != null
		) {
			return
		}
		if (isDirectChatUserId(destination)) {
			MatrixDirectChatDialogFragment.newInstance(destination)
				.showNow(supportFragmentManager, MatrixDirectChatDialogFragment.TAG)
		} else {
			MatrixJoinRoomDialogFragment.newInstance(destination)
				.showNow(supportFragmentManager, MatrixJoinRoomDialogFragment.TAG)
		}
	}

	private fun renderDirectory(directory: MatrixDirectoryState) {
		val rooms = directory.rooms?.mapNotNull { room ->
			directoryDestination(room)?.let { it to room }
		}
		directoryStatus.text = when {
			directory.query.isEmpty() -> ""
			directory.searching -> getString(R.string.matrix_directory_searching)
			rooms == null -> getString(R.string.matrix_directory_failed)
			rooms.isEmpty() -> getString(R.string.matrix_directory_no_results)
			else -> resources.getQuantityString(
				R.plurals.matrix_directory_results,
				rooms.size,
				rooms.size,
			)
		}
		directoryResults.removeAllViews()
		rooms?.forEach { (destination, room) ->
			val button = Button(this)
			button.isAllCaps = false
			button.text = directoryLabel(destination, room)
			button.setOnClickListener {
				val current = model.state.value
				val ready = current?.snapshot?.let(::setupStep) == MatrixSetupStep.READY
				if (ready && current?.busy == false) showJoinConfirmation(destination)
			}
			directoryResults.addView(button)
		}
	}

	/** One line per field, so listed text cannot pose as another field or as the address. */
	private fun directoryLabel(destination: String, room: ConnectorRoomDirectory.Entry): String {
		val members = room.memberCount.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
		return listOfNotNull(
			directoryText(room.name),
			destination,
			directoryText(room.topic),
			resources.getQuantityString(R.plurals.matrix_directory_members, members, members),
		).joinToString("\n")
	}

	internal fun confirmJoinRoom(destination: String) {
		val trimmed = destination.trim()
		if (!::model.isInitialized || !isRoomJoinDestination(trimmed)) return
		model.joinRoom(trimmed)
	}

	internal fun confirmDirectChat(userId: String) {
		val trimmed = userId.trim()
		if (!::model.isInitialized || !isDirectChatUserId(trimmed)) return
		model.joinRoom(trimmed)
	}

	internal fun confirmSignOut(confirmed: Boolean) {
		model.logout(confirmed)
	}

	private fun render(state: MatrixSetupState) {
		val step = state.snapshot?.let(::setupStep)
		if (step != MatrixSetupStep.READY) {
			(supportFragmentManager.findFragmentByTag(MatrixJoinRoomDialogFragment.TAG) as? DialogFragment)
				?.dismissAllowingStateLoss()
			(
				supportFragmentManager.findFragmentByTag(MatrixDirectChatDialogFragment.TAG)
					as? DialogFragment
				)?.dismissAllowingStateLoss()
			(
				supportFragmentManager.findFragmentByTag(MatrixMarkAllReadDialogFragment.TAG)
					as? DialogFragment
				)?.dismissAllowingStateLoss()
		}
		homeserver.visibility = if (step == MatrixSetupStep.HOMESERVER) View.VISIBLE else View.GONE
		val credentialsVisible = step == MatrixSetupStep.CREDENTIALS
		username.visibility = if (credentialsVisible) View.VISIBLE else View.GONE
		password.visibility = username.visibility
		showPassword.visibility = username.visibility
		if (!credentialsVisible) {
			showPassword.isChecked = false
			username.text.clear()
			password.text.clear()
		}
		signOut.visibility = if (step == MatrixSetupStep.READY) View.VISIBLE else View.GONE
		signOut.isEnabled = !state.busy
		markAllRead.visibility = signOut.visibility
		markAllRead.isEnabled = !state.busy
		displayName.visibility = signOut.visibility
		changeDisplayName.visibility = signOut.visibility
		displayName.isEnabled = !state.busy
		changeDisplayName.isEnabled = !state.busy
		if (step != MatrixSetupStep.READY) {
			displayName.text.clear()
			displayName.error = null
		}
		directoryQuery.visibility = signOut.visibility
		directorySearch.visibility = signOut.visibility
		directoryStatus.visibility = signOut.visibility
		directoryResults.visibility = signOut.visibility
		directoryQuery.isEnabled = !state.busy
		directorySearch.isEnabled = !state.busy
		// A null snapshot only means the session has not been read yet, as after rotation.
		if (step != null && step != MatrixSetupStep.READY) {
			directoryQuery.text.clear()
			directoryQuery.error = null
			model.clearDirectorySearch()
		}
		roomIdentifier.visibility = signOut.visibility
		joinRoom.visibility = signOut.visibility
		roomIdentifier.isEnabled = !state.busy
		if (step != MatrixSetupStep.READY) roomIdentifier.error = null
		joinRoom.isEnabled = !state.busy
		groupName.visibility = signOut.visibility
		createGroup.visibility = signOut.visibility
		groupName.isEnabled = !state.busy
		createGroup.isEnabled = !state.busy
		renderRecoveryKey(step == MatrixSetupStep.READY, state.busy)
		val openRoom = state.openedRoomId
		if (openRoom != null) {
			model.clearOpenedRoom()
			roomIdentifier.text.clear()
			groupName.text.clear()
			startActivity(
				ConnectorConversationActivity.intent(
					this,
					ConnectorSources.MATRIX_ID,
					openRoom,
				),
			)
		}
		val canSubmit = step == MatrixSetupStep.HOMESERVER || credentialsVisible
		submit.visibility = if (canSubmit) View.VISIBLE else View.GONE
		submit.isEnabled = !state.busy
		changeHomeserver.visibility = if (credentialsVisible) View.VISIBLE else View.GONE
		changeHomeserver.isEnabled = !state.busy
		homeserver.isEnabled = !state.busy
		username.isEnabled = !state.busy
		password.isEnabled = !state.busy
		showPassword.isEnabled = !state.busy
		submit.setText(if (credentialsVisible) R.string.matrix_sign_in else R.string.matrix_continue)
		val error = state.snapshot?.errorDetail
		val message = when {
			state.busy && state.markingAllRead -> R.string.matrix_marking_all_read
			state.busy -> R.string.matrix_working
			state.logoutFailed -> R.string.matrix_sign_out_failed
			state.groupFailed && step == MatrixSetupStep.READY -> R.string.matrix_group_failed
			state.directChatFailed && step == MatrixSetupStep.READY ->
				R.string.matrix_direct_chat_failed
			state.markedAllRead == true && step == MatrixSetupStep.READY ->
				R.string.matrix_all_read
			state.markedAllRead == false && step == MatrixSetupStep.READY ->
				R.string.matrix_mark_all_read_failed
			state.displayNameChanged == true && step == MatrixSetupStep.READY ->
				R.string.matrix_display_name_changed
			state.displayNameChanged == false && step == MatrixSetupStep.READY ->
				R.string.matrix_display_name_failed
			state.keysRecovered == true && step == MatrixSetupStep.READY ->
				R.string.matrix_recovery_succeeded
			state.keysRecovered == false && step == MatrixSetupStep.READY ->
				R.string.matrix_recovery_failed
			state.actionFailed && step == MatrixSetupStep.READY -> R.string.matrix_join_failed
			state.roomJoined -> R.string.matrix_room_joined
			step == MatrixSetupStep.READY -> R.string.matrix_ready
			error == RecoverableErrorDetail.UNSUPPORTED_AUTH_STEP -> R.string.matrix_unsupported
			error == RecoverableErrorDetail.DEVICE_KEYSTORE_UNAVAILABLE ||
				error == RecoverableErrorDetail.PERSISTED_SESSION_IDENTITY_UNVERIFIED ->
				R.string.matrix_store_failed
			error == RecoverableErrorDetail.SESSION_EXPIRED -> R.string.matrix_session_expired
			error == RecoverableErrorDetail.RATE_LIMITED -> R.string.matrix_rate_limited
			step == MatrixSetupStep.UNAVAILABLE -> R.string.matrix_unavailable
			// A thrown action keeps the previous snapshot, so its error detail may be stale.
			state.actionFailed -> R.string.matrix_setup_failed
			error == RecoverableErrorDetail.INVALID_HOMESERVER -> R.string.matrix_invalid_homeserver
			error == RecoverableErrorDetail.HOMESERVER_DISCOVERY_FAILED ->
				R.string.matrix_discovery_failed
			error == RecoverableErrorDetail.INVALID_CREDENTIALS ->
				R.string.matrix_invalid_credentials
			error != null && error != RecoverableErrorDetail.NONE -> R.string.matrix_setup_failed
			credentialsVisible -> R.string.matrix_sign_in
			else -> R.string.matrix_homeserver
		}
		val waitSeconds = rateLimitWaitSeconds(state.snapshot?.retryAfterMs)
		if (message == R.string.matrix_rate_limited && waitSeconds != null) {
			status.text = resources.getQuantityString(
				R.plurals.matrix_rate_limited_wait,
				waitSeconds,
				waitSeconds,
			)
		} else {
			status.setText(message)
		}
		renderAccount(account, copyId, state.snapshot, shareLink)
		renderConnectedHomeserver(connectedHomeserver, copyHomeserver, state.snapshot)
		renderSignInHomeserver(signInHomeserver, state.snapshot)

		val ready = step == MatrixSetupStep.READY
		renderRecoveryUnavailable(recoveryUnavailable, state)
		deviceTrust.visibility = if (ready) View.VISIBLE else View.GONE
		deviceTrust.setText(
			if (state.deviceTrustState == MatrixDeviceTrustState.VERIFIED) {
				R.string.matrix_device_verified
			} else {
				R.string.matrix_device_unverified
			},
		)
		when (val vState = if (ready) state.verificationState else MatrixVerificationState.Idle) {
			is MatrixVerificationState.Idle -> {
				verifyDevice.visibility =
					if (ready && state.deviceTrustState != MatrixDeviceTrustState.VERIFIED) {
						View.VISIBLE
					} else {
						View.GONE
					}
				verifyDevice.isEnabled = !state.busy
				verificationData.visibility = View.GONE
				verificationActions.visibility = View.GONE
				cancelVerification.visibility = View.GONE
			}
			is MatrixVerificationState.Requesting, is MatrixVerificationState.AwaitingPeer -> {
				verifyDevice.visibility = View.GONE
				verificationData.visibility = View.VISIBLE
				showVerificationText(getString(R.string.matrix_verification_waiting))
				verificationActions.visibility = View.GONE
				cancelVerification.visibility = View.VISIBLE
				cancelVerification.isEnabled = !state.busy
			}
			is MatrixVerificationState.Comparing -> {
				verifyDevice.visibility = View.GONE
				verificationData.visibility = View.VISIBLE
				val list = vState.emojis.withIndex().joinToString("\n") { (index, emoji) ->
					"${index + 1}. ${emoji.symbol} ${emoji.description}"
				}
				showVerificationText(list)
				verificationActions.visibility = View.VISIBLE
				confirmVerification.isEnabled = !state.busy && vState.emojis.isNotEmpty()
				declineVerification.isEnabled = !state.busy
				cancelVerification.visibility = View.VISIBLE
				cancelVerification.isEnabled = !state.busy
			}
			is MatrixVerificationState.Verified -> {
				verifyDevice.visibility = View.GONE
				verificationData.visibility = View.VISIBLE
				showVerificationText(getString(R.string.matrix_verification_success))
				verificationActions.visibility = View.GONE
				cancelVerification.visibility = View.GONE
			}
			is MatrixVerificationState.Cancelled,
			is MatrixVerificationState.Failed,
			is MatrixVerificationState.TimedOut,
			-> {
				verifyDevice.visibility = View.VISIBLE
				verifyDevice.isEnabled = !state.busy
				verificationData.visibility = View.VISIBLE
				val res = when (vState) {
					MatrixVerificationState.Failed -> R.string.matrix_verification_failed
					MatrixVerificationState.TimedOut -> R.string.matrix_verification_timed_out
					else -> R.string.matrix_verification_cancelled
				}
				showVerificationText(getString(res))
				verificationActions.visibility = View.GONE
				cancelVerification.visibility = View.GONE
			}
		}

		if (step == MatrixSetupStep.READY) {
			(getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
				.hideSoftInputFromWindow(password.windowToken, 0)
		}
	}

	private fun renderRecoveryKey(ready: Boolean, busy: Boolean) {
		recoveryKey.visibility = if (ready) View.VISIBLE else View.GONE
		recoverKeys.visibility = recoveryKey.visibility
		recoveryKey.isEnabled = !busy
		recoverKeys.isEnabled = !busy
		if (ready) {
			window.addFlags(FLAG_SECURE)
		} else {
			recoveryKey.text.clear()
			if (!PREVENT_SCREENSHOTS) window.clearFlags(FLAG_SECURE)
		}
	}

	/** Setting equal text again would make screen readers repeat this live region. */
	private fun showVerificationText(text: String) {
		if (verificationData.text.toString() != text) verificationData.text = text
	}

	override fun onStop() {
		if (::password.isInitialized) {
			showPassword.isChecked = false
			password.text.clear()
			recoveryKey.text.clear()
		}
		super.onStop()
	}
}

class MatrixJoinRoomDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "MatrixJoinRoomDialogFragment"
		private const val ARG_DESTINATION = "destination"

		fun newInstance(destination: String) = MatrixJoinRoomDialogFragment().apply {
			arguments = Bundle().apply { putString(ARG_DESTINATION, destination) }
		}
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as MatrixSetupActivity
		val destination = requireArguments().getString(ARG_DESTINATION).orEmpty().trim()
		val messageRes = if (destination.startsWith("#")) {
			R.string.matrix_join_room_confirm_alias
		} else {
			R.string.matrix_join_room_confirm_id
		}
		var handled = false
		return AlertDialog.Builder(activity)
			.setTitle(R.string.matrix_join_room)
			.setMessage(activity.getString(messageRes, destination))
			.setNegativeButton(R.string.cancel, null)
			.setPositiveButton(R.string.matrix_join_room) { _, _ ->
				if (!handled) {
					handled = true
					activity.confirmJoinRoom(destination)
				}
			}
			.create()
	}
}

class MatrixMarkAllReadDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "MatrixMarkAllReadDialogFragment"
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as MatrixSetupActivity
		return AlertDialog.Builder(activity)
			.setTitle(R.string.matrix_mark_all_read)
			.setMessage(R.string.matrix_mark_all_read_confirmation)
			.setNegativeButton(R.string.cancel, null)
			.setPositiveButton(R.string.matrix_mark_all_read) { _, _ -> activity.confirmMarkAllRead() }
			.create()
	}
}

class MatrixDirectChatDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "MatrixDirectChatDialogFragment"
		private const val ARG_USER_ID = "user_id"

		fun newInstance(userId: String) = MatrixDirectChatDialogFragment().apply {
			arguments = Bundle().apply { putString(ARG_USER_ID, userId) }
		}
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as MatrixSetupActivity
		val userId = requireArguments().getString(ARG_USER_ID).orEmpty().trim()
		var handled = false
		return AlertDialog.Builder(activity)
			.setTitle(R.string.matrix_start_direct_chat)
			.setMessage(activity.getString(R.string.matrix_direct_chat_confirm, userId))
			.setNegativeButton(R.string.cancel, null)
			.setPositiveButton(R.string.matrix_start_direct_chat) { _, _ ->
				if (!handled) {
					handled = true
					activity.confirmDirectChat(userId)
				}
			}
			.create()
	}
}

private val MATRIX_ROOM_DESTINATION_REGEX = Regex("[!#][^\\s:]+:[^\\s]+")
private val MATRIX_DIRECT_CHAT_USER_ID_REGEX = Regex("@[^\\s:]+:[^\\s]+")

private val MATRIX_URI_REGEX = Regex("(?i:matrix):(r|u|roomid)/([^/?#]+)(?:\\?[^#]*)?")

internal fun matrixUriIdentifier(uri: String): String? {
	// Split before decoding so escaped localpart slashes cannot introduce an event path.
	val (type, encoded) = MATRIX_URI_REGEX.matchEntire(uri)?.destructured ?: return null
	val sigil = when (type) {
		"r" -> '#'
		"u" -> '@'
		"roomid" -> '!'
		else -> return null
	}
	val identifier = decodeMatrixIdentifier("$sigil$encoded") ?: return null
	return identifier.takeUnless {
		(type != "r" && it[1] in "#@!") ||
			it.substringAfter(':').any { c -> c in "/?#" }
	}
}

private val MATRIX_TO_LINK_REGEX =
	Regex("https?://matrix\\.to/#/([^/?]+)(?:[/?].*)?", RegexOption.IGNORE_CASE)

/**
 * The room or user identifier named by a matrix.to [link], or null if it is not one. Event ids and
 * query parameters such as via servers are dropped.
 */
internal fun matrixToIdentifier(link: String): String? {
	val encoded = MATRIX_TO_LINK_REGEX.matchEntire(link)?.groupValues?.get(1) ?: return null
	return decodeMatrixIdentifier(encoded)
}

private fun decodeMatrixIdentifier(encoded: String): String? {
	val identifier = try {
		// URLDecoder is made for forms, where a plus means a space; in a link it is literal.
		URLDecoder.decode(encoded.replace("+", "%2B"), "UTF-8")
	} catch (_: IllegalArgumentException) {
		return null
	}
	// Encoding must not smuggle invisible characters into the confirmation dialog.
	return identifier.takeIf {
		isSafeText(it) &&
			'\uFFFD' !in it &&
			(isRoomJoinDestination(it) || isDirectChatUserId(it))
	}
}

internal fun isRoomJoinDestination(identifier: String): Boolean =
	MATRIX_ROOM_DESTINATION_REGEX.matches(identifier)

internal fun isDirectChatUserId(identifier: String): Boolean =
	MATRIX_DIRECT_CHAT_USER_ID_REGEX.matches(identifier)

class MatrixSignOutDialogFragment : DialogFragment() {
	companion object {
		const val TAG = "MatrixSignOutDialogFragment"
	}

	override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
		val activity = requireActivity() as MatrixSetupActivity
		return AlertDialog.Builder(activity)
			.setTitle(R.string.matrix_sign_out)
			.setMessage(
				if (ConnectorDraftStore.hasDrafts(ConnectorSources.MATRIX_ID)) {
					R.string.matrix_sign_out_confirmation_drafts
				} else {
					R.string.matrix_sign_out_confirmation
				},
			)
			.setNegativeButton(R.string.cancel) { _, _ -> activity.confirmSignOut(false) }
			.setPositiveButton(R.string.matrix_sign_out) { _, _ -> activity.confirmSignOut(true) }
			.create()
	}
}

internal fun ownMatrixLink(userId: String?): String? {
	val trimmed = userId?.trim() ?: return null
	if (!isDirectChatUserId(trimmed) || !isSafeText(trimmed) || '\uFFFD' in trimmed) return null
	return "https://matrix.to/#/${Uri.encode(trimmed)}"
}

internal fun renderAccount(
	account: TextView,
	copyId: Button,
	snapshot: MatrixAuthSession.Snapshot?,
	shareLink: Button? = null,
) {
	val userId = signedInUserId(snapshot)
	account.visibility = if (userId != null) View.VISIBLE else View.GONE
	copyId.visibility = account.visibility
	val link = ownMatrixLink(userId)
	shareLink?.visibility = if (link != null) View.VISIBLE else View.GONE
	if (userId == null) {
		account.text = ""
		copyId.setOnClickListener(null)
		shareLink?.setOnClickListener(null)
		return
	}
	val context = account.context
	account.text = context.getString(R.string.matrix_signed_in_as, userId)
	copyId.setOnClickListener { copySensitiveText(context, copyId.text, userId) }
	shareLink?.setOnClickListener(
		link?.let { target -> View.OnClickListener { shareOwnMatrixLink(context, target) } },
	)
}

private fun shareOwnMatrixLink(context: Context, link: String) {
	val activity = context as? Activity
	if (activity != null && (activity.isFinishing || activity.isDestroyed)) return
	val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
	val chooser = Intent.createChooser(send, null)
	if (activity == null) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
	try {
		context.startActivity(chooser)
	} catch (_: ActivityNotFoundException) {
		Toast.makeText(context, R.string.error_start_activity, Toast.LENGTH_SHORT).show()
	}
}

internal fun renderConnectedHomeserver(
	view: TextView,
	copyHomeserver: Button,
	snapshot: MatrixAuthSession.Snapshot?,
) {
	val url = connectedHomeserverUrl(snapshot)
	view.visibility = if (url != null) View.VISIBLE else View.GONE
	view.text = url?.let { view.context.getString(R.string.matrix_connected_homeserver, it) }.orEmpty()
	copyHomeserver.visibility = view.visibility
	if (url == null) {
		copyHomeserver.setOnClickListener(null)
		return
	}
	copyHomeserver.setOnClickListener {
		copySensitiveText(view.context, copyHomeserver.text, url)
	}
}

private fun copySensitiveText(context: Context, label: CharSequence, text: String) {
	val clip = ClipData.newPlainText(label, text)
	if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
		clip.description.extras = PersistableBundle().apply {
			putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
		}
	}
	val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
	clipboard.setPrimaryClip(clip)
}

internal fun renderSignInHomeserver(view: TextView, snapshot: MatrixAuthSession.Snapshot?) {
	val host = signInHomeserverHost(snapshot)
	view.visibility = if (host != null) View.VISIBLE else View.GONE
	view.text = host?.let { view.context.getString(R.string.matrix_sign_in_homeserver, it) }.orEmpty()
}

internal fun signInHomeserverHost(snapshot: MatrixAuthSession.Snapshot?): String? {
	if (snapshot == null || setupStep(snapshot) != MatrixSetupStep.CREDENTIALS) return null
	return extractHomeserverHost(snapshot.homeserverUrl)
}

internal fun extractHomeserverHost(homeserverUrl: String?): String? {
	val trimmed = homeserverUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
	val hasExplicitScheme = trimmed.startsWith("http://", ignoreCase = true) ||
		trimmed.startsWith("https://", ignoreCase = true)
	val candidate = when {
		hasExplicitScheme -> trimmed
		trimmed.contains("://") -> return null
		else -> "https://$trimmed"
	}
	val uri = try {
		URI(candidate)
	} catch (_: URISyntaxException) {
		return null
	}
	if (!hasExplicitScheme &&
		(
			uri.rawUserInfo != null ||
				(!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") ||
				uri.rawQuery != null ||
				uri.rawFragment != null
			)
	) {
		return null
	}
	val scheme = uri.scheme?.lowercase(Locale.ROOT)
	if (scheme != "http" && scheme != "https") return null
	val host = uri.host?.trim()?.takeIf(::isSafeText)?.lowercase(Locale.ROOT) ?: return null
	val port = uri.port
	if (port != -1 && port !in 1..65535) return null
	val defaultPort = if (scheme == "https") 443 else 80
	return if (port == -1 || port == defaultPort) host else "$host:$port"
}

/** True if [text] is non-empty without whitespace, control or other invisible characters. */
internal fun isSafeText(text: String): Boolean {
	if (text.isEmpty()) return false
	var index = 0
	while (index < text.length) {
		val cp = text.codePointAt(index)
		index += Character.charCount(cp)
		if (Character.isISOControl(cp) || Character.isWhitespace(cp)) return false
		when (Character.getType(cp)) {
			Character.FORMAT.toInt(),
			Character.CONTROL.toInt(),
			Character.SURROGATE.toInt(),
			Character.PRIVATE_USE.toInt(),
			Character.UNASSIGNED.toInt(),
			-> return false
		}
	}
	return true
}

private const val MAX_DIRECTORY_TEXT_LENGTH = 100

/** What joining a listed room uses: its alias if usable, else its ID; null if neither is. */
internal fun directoryDestination(room: ConnectorRoomDirectory.Entry): String? =
	listOfNotNull(room.alias, room.roomId).firstOrNull {
		it.length <= 255 && isSafeText(it) && '\uFFFD' !in it && isRoomJoinDestination(it)
	}

/** Listed text on one bounded line without control or bidirectional characters, or null. */
internal fun directoryText(text: String?): String? {
	val cleaned = text.orEmpty().take(MAX_DIRECTORY_TEXT_LENGTH * 4)
		.replace(Regex("[\\p{Cf}\\p{Cs}\\p{Co}]"), "")
		.replace(Regex("[\\s\\p{Z}\\p{Cc}]+"), " ")
		.trim()
	if (cleaned.length <= MAX_DIRECTORY_TEXT_LENGTH) return cleaned.ifEmpty { null }
	val cut = cleaned.take(MAX_DIRECTORY_TEXT_LENGTH)
	return (if (cut.last().isHighSurrogate()) cut.dropLast(1) else cut) + "…"
}

private const val MAX_RATE_LIMIT_WAIT_SECONDS = 300

/** Whole seconds to show for a server retry hint, rounded up and capped; null if unusable. */
internal fun rateLimitWaitSeconds(retryAfterMs: Long?): Int? {
	if (retryAfterMs == null || retryAfterMs <= 0) return null
	val seconds = retryAfterMs / 1000 + if (retryAfterMs % 1000 == 0L) 0 else 1
	return minOf(seconds, MAX_RATE_LIMIT_WAIT_SECONDS.toLong()).toInt()
}

internal fun renderRecoveryUnavailable(view: TextView, state: MatrixSetupState) {
	val ready = state.snapshot?.let(::setupStep) == MatrixSetupStep.READY
	view.visibility = if (ready) View.VISIBLE else View.GONE
}
