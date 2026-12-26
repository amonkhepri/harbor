package org.briarproject.briar.android.matrix

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Looper
import android.os.Parcelable
import android.text.method.PasswordTransformationMethod
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistryController
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.android.contact.MatrixPostedNotifications
import org.briarproject.briar.api.android.LockManager
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixAuthSession.Snapshot
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField
import java.lang.reflect.Proxy
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixSetupActivityTest {
	private companion object {
		const val SYNTHETIC_PASSWORD = "synthetic-Passw0rd"
	}

	@Test fun rateLimitedStatusShowsBoundedRoundedUpWaitAndKeepsRetryInput() {
		val generic = "Homeserver rate limit reached. Please wait before retrying."
		for ((retryAfterMs, expected) in listOf(
			null to generic,
			0L to generic,
			-5L to generic,
			1L to "Homeserver rate limit reached. Please wait 1 second before retrying.",
			1500L to "Homeserver rate limit reached. Please wait 2 seconds before retrying.",
			45000L to "Homeserver rate limit reached. Please wait 45 seconds before retrying.",
			Long.MAX_VALUE to
				"Homeserver rate limit reached. Please wait 300 seconds before retrying.",
		)) {
			val session = FakeJoinSession()
			session.current = Snapshot(
				MatrixAuthState.RECOVERABLE_ERROR,
				RecoverableErrorDetail.RATE_LIMITED,
				"https://matrix.example.org",
				retryAfterMs = retryAfterMs,
			)
			val (activity, _) = attachReadySetupActivity(session)
			assertEquals(
				expected,
				activity.findViewById<TextView>(R.id.matrixStatus).text.toString(),
			)
			val username = activity.findViewById<EditText>(R.id.matrixUsername)
			val submit = activity.findViewById<Button>(R.id.matrixSubmit)
			assertTrue(username.isEnabled)
			assertTrue(submit.isEnabled)
			username.setText("retry")
			submit.performClick()
			shadowOf(Looper.getMainLooper()).idle()
			assertEquals(listOf("retry"), session.submittedUsernames)
		}
	}

	@Test fun copiesFullSensitiveMatrixIdAndRemovesActionOnSignOut() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		val layout = LayoutInflater.from(app).inflate(R.layout.activity_matrix_setup, null)
		val account = layout.findViewById<TextView>(R.id.matrixAccount)
		val copyId = layout.findViewById<Button>(R.id.matrixCopyId)
		assertEquals(View.GONE, copyId.visibility)
		val id = "@alice.test:example.org:8448"
		val ready = Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, userId = id)
		renderAccount(account, copyId, ready)
		assertEquals(View.VISIBLE, copyId.visibility)
		copyId.performClick()
		val clipboard = app.getSystemService(ClipboardManager::class.java)!!
		val clip = requireNotNull(clipboard.primaryClip)
		assertEquals(1, clip.itemCount)
		assertEquals(id, clip.getItemAt(0).text.toString())
		assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))

		renderAccount(account, copyId, ready.copy(authState = MatrixAuthState.HOMESERVER_ENTRY))
		assertEquals(View.GONE, copyId.visibility)
		assertFalse(copyId.performClick())
	}

	@Test fun homeserverLineTracksReadySnapshotAndClearsStaleText() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		val layout = LayoutInflater.from(app).inflate(R.layout.activity_matrix_setup, null)
		val line = layout.findViewById<TextView>(R.id.matrixConnectedHomeserver)
		val copy = layout.findViewById<Button>(R.id.matrixCopyHomeserver)
		assertEquals(View.GONE, line.visibility)
		assertEquals(View.GONE, copy.visibility)
		val ready = Snapshot(MatrixAuthState.READY, RecoverableErrorDetail.NONE, "https://example.org")
		renderConnectedHomeserver(line, copy, ready)
		assertEquals(View.VISIBLE, line.visibility)
		assertEquals(View.VISIBLE, copy.visibility)
		assertEquals("Homeserver: https://example.org", line.text.toString())
		for (snapshot in listOf(
			ready.copy(authState = MatrixAuthState.CLOSED),
			ready.copy(homeserverUrl = null),
			null,
		)) {
			renderConnectedHomeserver(line, copy, snapshot)
			assertEquals(View.GONE, line.visibility)
			assertEquals("", line.text.toString())
			assertEquals(View.GONE, copy.visibility)
			assertFalse(copy.performClick())
			renderConnectedHomeserver(line, copy, ready)
		}
	}

	@Test fun copiesExactSensitiveHomeserverUrlAndHidesActionOnSignOut() {
		val session = FakeJoinSession()
		val (activity, model) = attachReadySetupActivity(session)
		val copy = activity.findViewById<Button>(R.id.matrixCopyHomeserver)
		assertEquals(View.VISIBLE, copy.visibility)
		copy.performClick()
		val clipboard = activity.getSystemService(ClipboardManager::class.java)!!
		val clip = requireNotNull(clipboard.primaryClip)
		assertEquals(1, clip.itemCount)
		assertEquals("https://matrix.example.org", clip.getItemAt(0).text.toString())
		assertTrue(clip.description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))

		model.logout(true)
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(View.GONE, copy.visibility)
		assertFalse(copy.performClick())
	}

	@Test fun onlyConfirmedSignOutCancelsPostedMatrixAlerts() {
		val (activity, _) = attachReadySetupActivity(FakeJoinSession())
		val manager = activity.getSystemService(NotificationManager::class.java)!!
		manager.createNotificationChannel(
			NotificationChannel("contacts", "Messages", NotificationManager.IMPORTANCE_DEFAULT),
		)
		val alert = Notification.Builder(activity, "contacts")
			.setSmallIcon(R.drawable.notification_private_message)
			.build()
		listOf("room-a", "room-b").forEach {
			MatrixPostedNotifications.post(activity.application, it, alert)
		}
		manager.notify(7, alert)
		manager.notify("unrelated", 0, alert)

		activity.confirmSignOut(false)
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(4, manager.activeNotifications.size)
		activity.confirmSignOut(true)
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(
			setOf(null, "unrelated"),
			manager.activeNotifications.map { it.tag }.toSet(),
		)
	}

	@Test fun signOutWarnsAboutDraftsThatOnlyConfirmingDiscards() {
		val (activity, _) = attachReadySetupActivity(FakeJoinSession())
		val room = "!room:example.org"
		fun choose(button: Int, expectedMessage: Int) {
			activity.findViewById<Button>(R.id.matrixSignOut).performClick()
			activity.supportFragmentManager.executePendingTransactions()
			val fragment = activity.supportFragmentManager
				.findFragmentByTag(MatrixSignOutDialogFragment.TAG) as MatrixSignOutDialogFragment
			val dialog = fragment.dialog as AlertDialog
			assertEquals(
				activity.getString(expectedMessage),
				dialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
			)
			dialog.getButton(button).performClick()
			shadowOf(Looper.getMainLooper()).idle()
		}
		try {
			choose(AlertDialog.BUTTON_NEGATIVE, R.string.matrix_sign_out_confirmation)
			ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, room, "Synthetic draft")
			choose(AlertDialog.BUTTON_NEGATIVE, R.string.matrix_sign_out_confirmation_drafts)
			assertTrue(ConnectorDraftStore.hasDrafts(ConnectorSources.MATRIX_ID))
			choose(AlertDialog.BUTTON_POSITIVE, R.string.matrix_sign_out_confirmation_drafts)
			assertFalse(ConnectorDraftStore.hasDrafts(ConnectorSources.MATRIX_ID))
		} finally {
			ConnectorDraftStore.clearAll()
		}
	}

	@Test fun signInHomeserverShowsDiscoveredHostBesideCredentialsAndClearsOnBackNavigation() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		val layout = LayoutInflater.from(app).inflate(R.layout.activity_matrix_setup, null)
		val homeserverInput = layout.findViewById<EditText>(R.id.matrixHomeserver)
		val signInHomeserver = layout.findViewById<TextView>(R.id.matrixSignInHomeserver)
		val username = layout.findViewById<EditText>(R.id.matrixUsername)
		assertEquals(View.GONE, signInHomeserver.visibility)
		val container = signInHomeserver.parent as ViewGroup
		assertEquals(container.indexOfChild(username) - 1, container.indexOfChild(signInHomeserver))

		val typedDomain = "chat.example.org"
		val discoveredEndpoint = "https://matrix.hosted.example:8448/"
		homeserverInput.setText(typedDomain)

		val session = object : MatrixAuthSession {
			var current = Snapshot(MatrixAuthState.CLOSED, RecoverableErrorDetail.NONE)
			override fun getSnapshot() = current
			override fun start() {
				current = Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE)
			}
			override fun submitHomeserver(homeserverUrl: String) {
				assertEquals(typedDomain, homeserverUrl)
				current = Snapshot(
					MatrixAuthState.CREDENTIAL_ENTRY,
					RecoverableErrorDetail.NONE,
					discoveredEndpoint,
				)
			}
			override fun submitCredentials(username: String, password: String) = Unit
			override fun logout() = Unit
			override fun close() = Unit
		}
		val direct = Executor { it.run() }
		val model = MatrixSetupViewModel(session, direct, enabled = true, mainExecutor = direct)

		model.start()
		shadowOf(Looper.getMainLooper()).idle()
		renderSignInHomeserver(signInHomeserver, model.state.value?.snapshot)
		assertEquals(View.GONE, signInHomeserver.visibility)
		assertEquals("", signInHomeserver.text.toString())

		model.submitHomeserver(homeserverInput.text.toString())
		shadowOf(Looper.getMainLooper()).idle()
		val credentialSnapshot = requireNotNull(model.state.value?.snapshot)
		renderSignInHomeserver(signInHomeserver, credentialSnapshot)
		assertEquals(View.VISIBLE, signInHomeserver.visibility)
		assertEquals("Signing in to matrix.hosted.example:8448", signInHomeserver.text.toString())
		assertFalse(signInHomeserver.text.toString().contains(typedDomain))

		for (detail in listOf(
			RecoverableErrorDetail.INVALID_CREDENTIALS,
			RecoverableErrorDetail.RATE_LIMITED,
			RecoverableErrorDetail.SESSION_EXPIRED,
		)) {
			renderSignInHomeserver(
				signInHomeserver,
				credentialSnapshot.copy(
					authState = MatrixAuthState.RECOVERABLE_ERROR,
					errorDetail = detail,
				),
			)
			assertEquals(View.VISIBLE, signInHomeserver.visibility)
			assertEquals("Signing in to matrix.hosted.example:8448", signInHomeserver.text.toString())
		}

		for (backSnapshot in listOf(
			Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE),
			Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE, discoveredEndpoint),
			Snapshot(
				MatrixAuthState.RECOVERABLE_ERROR,
				RecoverableErrorDetail.HOMESERVER_DISCOVERY_FAILED,
			),
			credentialSnapshot.copy(authState = MatrixAuthState.READY),
			credentialSnapshot.copy(authState = MatrixAuthState.CLOSED),
			null,
		)) {
			renderSignInHomeserver(signInHomeserver, backSnapshot)
			assertEquals(View.GONE, signInHomeserver.visibility)
			assertEquals("", signInHomeserver.text.toString())
			renderSignInHomeserver(signInHomeserver, credentialSnapshot)
		}
	}

	@Test fun signInHomeserverHostNormalizesValidEndpointsAndRejectsUnsafeValues() {
		assertEquals(
			"matrix.hosted.example",
			extractHomeserverHost("https://matrix.hosted.example:443/"),
		)
		assertEquals(
			"matrix.hosted.example",
			extractHomeserverHost("http://matrix.hosted.example:80/"),
		)
		assertEquals(
			"matrix.hosted.example:8448",
			extractHomeserverHost("https://matrix.hosted.example:8448/"),
		)
		assertEquals(
			"matrix.hosted.example:443",
			extractHomeserverHost("http://matrix.hosted.example:443"),
		)
		assertEquals("127.0.0.1:8008", extractHomeserverHost("http://127.0.0.1:8008"))
		assertEquals("[::1]:8448", extractHomeserverHost("https://[::1]:8448/"))
		assertEquals(
			"matrix.hosted.example",
			extractHomeserverHost("https://user:secret@Matrix.Hosted.Example/path?k=v#frag"),
		)
		assertEquals("matrix.hosted.example", extractHomeserverHost("matrix.hosted.example"))
		assertEquals("matrix.hosted.example:8448", extractHomeserverHost("matrix.hosted.example:8448"))

		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		val layout = LayoutInflater.from(app).inflate(R.layout.activity_matrix_setup, null)
		val signInHomeserver = layout.findViewById<TextView>(R.id.matrixSignInHomeserver)
		for (unsafe in listOf(
			null,
			" ",
			"ftp://matrix.hosted.example",
			"javascript:alert(1)",
			"mailto:alice@example.org",
			"https://",
			"https://matrix.hosted.example:70000",
			"https://evil\u202e.example.org",
			"https://evil\u200b.example.org",
		)) {
			assertNull(extractHomeserverHost(unsafe))
			renderSignInHomeserver(
				signInHomeserver,
				Snapshot(MatrixAuthState.CREDENTIAL_ENTRY, RecoverableErrorDetail.NONE, unsafe),
			)
			assertEquals(View.GONE, signInHomeserver.visibility)
			assertEquals("", signInHomeserver.text.toString())
		}
	}

	@Test fun showPasswordTogglesMaskingAndKeepsCursor() {
		val (activity, _) = attachReadySetupActivity(credentialSession())
		val password = activity.findViewById<EditText>(R.id.matrixPassword)
		val show = activity.findViewById<CheckBox>(R.id.matrixShowPassword)
		assertEquals(View.VISIBLE, show.visibility)
		assertEquals("Show password", show.contentDescription.toString())
		password.setText(SYNTHETIC_PASSWORD)
		password.setSelection(3, 5)
		assertMasked(activity)

		show.performClick()
		assertTrue(show.isChecked)
		assertNull(password.transformationMethod)
		assertEquals(3, password.selectionStart)
		assertEquals(5, password.selectionEnd)

		password.setSelection(4)
		show.performClick()
		assertMasked(activity)
		assertEquals(4, password.selectionStart)
		assertEquals(4, password.selectionEnd)
	}

	@Test fun submitStopAndStepChangeHidePasswordAgain() {
		val resets = listOf<(MatrixSetupActivity) -> Unit>(
			{ it.findViewById<Button>(R.id.matrixSubmit).performClick() },
			{ it.findViewById<EditText>(R.id.matrixPassword).onEditorAction(EditorInfo.IME_ACTION_GO) },
			{ stopWithoutLock(it) },
			{ it.findViewById<Button>(R.id.matrixChangeHomeserver).performClick() },
		)
		for (reset in resets) {
			val (activity, _) = attachReadySetupActivity(credentialSession())
			activity.findViewById<EditText>(R.id.matrixPassword).setText(SYNTHETIC_PASSWORD)
			activity.findViewById<CheckBox>(R.id.matrixShowPassword).performClick()

			reset(activity)
			shadowOf(Looper.getMainLooper()).idle()

			assertMasked(activity)
			assertEquals("", activity.findViewById<EditText>(R.id.matrixPassword).text.toString())
		}
	}

	@Test fun shownPasswordIsNeitherSavedNorLoggedAndRecreationHidesIt() {
		ShadowLog.clear()
		val (activity, _) = attachReadySetupActivity(credentialSession())
		activity.findViewById<EditText>(R.id.matrixUsername).setText("synthetic-user")
		activity.findViewById<EditText>(R.id.matrixPassword).setText(SYNTHETIC_PASSWORD)
		activity.findViewById<CheckBox>(R.id.matrixShowPassword).performClick()

		val saved = requireNotNull(activity.window.saveHierarchyState())
		// The saved username shows that these fields do reach the hierarchy state.
		val views = requireNotNull(saved.getSparseParcelableArray<Parcelable>("android:views"))
		assertNotNull(views.get(R.id.matrixUsername))
		assertNull(views.get(R.id.matrixPassword))
		assertNull(views.get(R.id.matrixShowPassword))
		assertFalse(views.toString().contains(SYNTHETIC_PASSWORD))

		val (recreated, _) = attachReadySetupActivity(credentialSession())
		recreated.window.restoreHierarchyState(saved)
		assertMasked(recreated)
		assertEquals("", recreated.findViewById<EditText>(R.id.matrixPassword).text.toString())
		assertTrue(
			ShadowLog.getLogs().none {
				it.msg.orEmpty().contains(SYNTHETIC_PASSWORD) ||
					it.throwable?.toString().orEmpty().contains(SYNTHETIC_PASSWORD)
			},
		)
	}

	private fun stopWithoutLock(activity: MatrixSetupActivity) {
		val lockManager = Proxy.newProxyInstance(
			LockManager::class.java.classLoader,
			arrayOf(LockManager::class.java),
		) { _, _, _ -> null }
		setField(activity, "lockManager", lockManager)
		callInstanceMethod<Unit>(activity, "onStop")
	}

	private fun assertMasked(activity: MatrixSetupActivity) {
		assertFalse(activity.findViewById<CheckBox>(R.id.matrixShowPassword).isChecked)
		assertTrue(
			activity.findViewById<EditText>(R.id.matrixPassword).transformationMethod
				is PasswordTransformationMethod,
		)
	}

	@Test fun directChatExtraPrefillsIdentifierWithoutSubmitting() {
		val session = FakeJoinSession()
		val (activity, _) = attachReadySetupActivity(session, userId = "@bob:example.org")
		val input = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
		assertEquals("@bob:example.org", input.text.toString())
		assertNull(shownDirectChatDialog(activity))
		assertTrue(session.preparedDirectChats.isEmpty())
		activity.findViewById<Button>(R.id.matrixJoinRoom).performClick()
		assertNotNull(shownDirectChatDialog(activity))
		assertTrue(session.preparedDirectChats.isEmpty())
	}

	@Test fun directChatExtraIgnoresInvalidIdsAndSubmitsNothingWhenSignedOut() {
		for (invalid in listOf("", "bob", "!room:example.org", "@bob:example.org extra")) {
			val (activity, _) = attachReadySetupActivity(FakeJoinSession(), userId = invalid)
			val input = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
			assertEquals("", input.text.toString())
		}

		val session = credentialSession()
		val (activity, _) = attachReadySetupActivity(session, userId = "@bob:example.org")
		val input = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
		assertEquals(View.GONE, input.visibility)
		assertEquals("@bob:example.org", input.text.toString())
		assertTrue(session.submittedUsernames.isEmpty())
		assertTrue(session.preparedDirectChats.isEmpty())
		assertNull(shownDirectChatDialog(activity))
	}

	@Test fun matrixLinkExtraPrefillsRoomOrUserAndJoinsOnlyAfterConfirmation() {
		for (identifier in listOf("#room:example.org", "!abc:example.org", "@bob:example.org")) {
			val session = FakeJoinSession()
			val (activity, _) = attachReadySetupActivity(session, linkIdentifier = identifier)
			val input = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
			assertEquals(identifier, input.text.toString())
			assertNull(shownJoinDialog(activity))
			assertNull(shownDirectChatDialog(activity))
			activity.findViewById<Button>(R.id.matrixJoinRoom).performClick()
			assertNotNull(shownJoinDialog(activity) ?: shownDirectChatDialog(activity))
			assertTrue(session.preparedJoins.isEmpty())
			assertTrue(session.preparedDirectChats.isEmpty())
		}
		val (activity, _) =
			attachReadySetupActivity(FakeJoinSession(), linkIdentifier = "\$event:example.org")
		assertEquals("", activity.findViewById<EditText>(R.id.matrixRoomIdentifier).text.toString())
	}

	private fun credentialSession() = FakeJoinSession().apply {
		current = Snapshot(
			MatrixAuthState.CREDENTIAL_ENTRY,
			RecoverableErrorDetail.NONE,
			"https://matrix.example.org",
		)
	}

	private class FakeJoinSession : MatrixAuthSession {
		var current = Snapshot(
			MatrixAuthState.READY,
			RecoverableErrorDetail.NONE,
			"https://matrix.example.org",
			"@alice:example.org",
		)
		val preparedJoins = mutableListOf<String>()
		val executedJoins = mutableListOf<String>()
		val preparedDirectChats = mutableListOf<String>()
		val executedDirectChats = mutableListOf<String>()
		var directRoomId = "!dm:example.org"
		val submittedHomeservers = mutableListOf<String>()
		val submittedUsernames = mutableListOf<String>()
		var failSubmit = false

		override fun getSnapshot() = current
		override fun start() = Unit
		override fun submitHomeserver(homeserverUrl: String) {
			check(!failSubmit)
			submittedHomeservers.add(homeserverUrl)
		}
		override fun submitCredentials(username: String, password: String) {
			submittedUsernames.add(username)
		}
		override fun changeHomeserver() {
			current = Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE)
		}
		override fun logout() {
			current = Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE)
		}
		override fun close() = Unit
		override fun prepareJoinRoom(identifier: String): (() -> Boolean)? {
			val trimmed = identifier.trim()
			if (!isRoomJoinDestination(trimmed)) return null
			preparedJoins.add(trimmed)
			return {
				executedJoins.add(trimmed)
				true
			}
		}
		override fun prepareDirectChat(userId: String): (() -> String?)? {
			val trimmed = userId.trim()
			if (!isDirectChatUserId(trimmed)) return null
			preparedDirectChats.add(trimmed)
			return {
				executedDirectChats.add(trimmed)
				directRoomId
			}
		}
	}

	private fun attachReadySetupActivity(
		session: FakeJoinSession,
		executor: Executor = Executor { it.run() },
		userId: String? = null,
		linkIdentifier: String? = null,
	): Pair<MatrixSetupActivity, MatrixSetupViewModel> {
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(MatrixSetupActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		if (userId != null) {
			activity.intent = MatrixSetupActivity.directChatIntent(app, userId)
		}
		if (linkIdentifier != null) {
			activity.intent = MatrixSetupActivity.identifierIntent(app, linkIdentifier)
		}
		getField<SavedStateRegistryController>(activity, "mSavedStateRegistryController")
			.performRestore(null)
		val fragments = getField<FragmentController>(activity, "mFragments")
		fragments.attachHost(null)
		fragments.dispatchCreate()
		fragments.dispatchActivityCreated()
		fragments.dispatchStart()
		fragments.dispatchResume()
		val lifecycle = activity.lifecycle as LifecycleRegistry
		lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
		lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_START)
		lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)

		val direct = Executor { it.run() }
		val model = MatrixSetupViewModel(session, executor, enabled = true, mainExecutor = direct)
		activity.bindSetupUi(model)
		model.start()
		shadowOf(Looper.getMainLooper()).idle()
		return activity to model
	}

	private fun shownJoinDialog(activity: MatrixSetupActivity): AlertDialog? = (
		activity.supportFragmentManager.findFragmentByTag(MatrixJoinRoomDialogFragment.TAG)
			as? MatrixJoinRoomDialogFragment
		)?.dialog as? AlertDialog

	private fun shownDirectChatDialog(activity: MatrixSetupActivity): AlertDialog? = (
		activity.supportFragmentManager.findFragmentByTag(MatrixDirectChatDialogFragment.TAG)
			as? MatrixDirectChatDialogFragment
		)?.dialog as? AlertDialog

	@Test fun setupErrorsExplainTheFailureAndKeepRetryControls() {
		val url = "https://matrix.example.org"
		for ((detail, homeserverUrl, expected) in listOf(
			Triple(
				RecoverableErrorDetail.INVALID_HOMESERVER,
				null,
				R.string.matrix_invalid_homeserver,
			),
			Triple(
				RecoverableErrorDetail.HOMESERVER_DISCOVERY_FAILED,
				null,
				R.string.matrix_discovery_failed,
			),
			Triple(
				RecoverableErrorDetail.INVALID_CREDENTIALS,
				url,
				R.string.matrix_invalid_credentials,
			),
			Triple(RecoverableErrorDetail.LOGIN_FAILED, url, R.string.matrix_setup_failed),
		)) {
			val session = FakeJoinSession()
			session.current = Snapshot(MatrixAuthState.RECOVERABLE_ERROR, detail, homeserverUrl)
			val (activity, _) = attachReadySetupActivity(session)
			val status = activity.findViewById<TextView>(R.id.matrixStatus)
			assertEquals(activity.getString(expected), status.text.toString())

			val credentials = homeserverUrl != null
			val homeserver = activity.findViewById<EditText>(R.id.matrixHomeserver)
			val username = activity.findViewById<EditText>(R.id.matrixUsername)
			val password = activity.findViewById<EditText>(R.id.matrixPassword)
			val input = if (credentials) username else homeserver
			val submit = activity.findViewById<Button>(R.id.matrixSubmit)
			assertEquals(View.VISIBLE, input.visibility)
			assertTrue(input.isEnabled)
			assertEquals(View.VISIBLE, submit.visibility)
			assertTrue(submit.isEnabled)
			assertEquals(if (credentials) View.VISIBLE else View.GONE, password.visibility)

			input.setText("retry")
			submit.performClick()
			shadowOf(Looper.getMainLooper()).idle()
			assertEquals(
				listOf("retry"),
				if (credentials) session.submittedUsernames else session.submittedHomeservers,
			)
		}
	}

	@Test fun changeHomeserverClearsCredentialsAndReturnsToHomeserverEntry() {
		val session = FakeJoinSession()
		session.current = Snapshot(
			MatrixAuthState.CREDENTIAL_ENTRY,
			RecoverableErrorDetail.NONE,
			"https://matrix.example.org",
		)
		val (activity, _) = attachReadySetupActivity(session)
		val change = activity.findViewById<Button>(R.id.matrixChangeHomeserver)
		val username = activity.findViewById<EditText>(R.id.matrixUsername)
		val password = activity.findViewById<EditText>(R.id.matrixPassword)
		val signInHomeserver = activity.findViewById<TextView>(R.id.matrixSignInHomeserver)
		assertEquals(View.VISIBLE, change.visibility)
		assertEquals(View.VISIBLE, signInHomeserver.visibility)
		username.setText("alice")
		password.setText("secret")

		change.performClick()
		shadowOf(Looper.getMainLooper()).idle()

		assertEquals(View.GONE, change.visibility)
		assertEquals("", username.text.toString())
		assertEquals("", password.text.toString())
		assertEquals(View.GONE, signInHomeserver.visibility)
		assertEquals("", signInHomeserver.text.toString())
		val homeserver = activity.findViewById<EditText>(R.id.matrixHomeserver)
		assertEquals(View.VISIBLE, homeserver.visibility)
		homeserver.setText("second.example.org")
		activity.findViewById<Button>(R.id.matrixSubmit).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(listOf("second.example.org"), session.submittedHomeservers)
		assertTrue(session.submittedUsernames.isEmpty())
	}

	@Test fun keyboardGoAndDoneSubmitHomeserverOnceAndNotWhileBusy() {
		for (action in listOf(EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_DONE)) {
			val session = FakeJoinSession()
			session.current = Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE)
			val queued = mutableListOf<Runnable>()
			val (activity, _) = attachReadySetupActivity(session, Executor { queued.add(it) })
			queued.removeAt(0).run()
			shadowOf(Looper.getMainLooper()).idle()
			val homeserver = activity.findViewById<EditText>(R.id.matrixHomeserver)
			assertEquals(EditorInfo.IME_ACTION_GO, homeserver.imeOptions)
			homeserver.setText("example.org")

			homeserver.onEditorAction(action)
			assertFalse(activity.findViewById<Button>(R.id.matrixSubmit).isEnabled)
			homeserver.onEditorAction(action)

			assertEquals(1, queued.size)
			queued.removeAt(0).run()
			assertEquals(listOf("example.org"), session.submittedHomeservers)
			assertTrue(session.submittedUsernames.isEmpty())
		}
	}

	@Test fun keyboardNextMovesToPasswordAndGoSignsInOnceThenClearsIt() {
		val session = FakeJoinSession()
		session.current = Snapshot(
			MatrixAuthState.CREDENTIAL_ENTRY,
			RecoverableErrorDetail.NONE,
			"https://matrix.example.org",
		)
		val queued = mutableListOf<Runnable>()
		val (activity, _) = attachReadySetupActivity(session, Executor { queued.add(it) })
		queued.removeAt(0).run()
		shadowOf(Looper.getMainLooper()).idle()
		val username = activity.findViewById<EditText>(R.id.matrixUsername)
		val password = activity.findViewById<EditText>(R.id.matrixPassword)
		username.setText("alice")
		assertTrue(username.requestFocus())

		username.onEditorAction(EditorInfo.IME_ACTION_NEXT)
		assertTrue(password.isFocused)
		assertTrue(queued.isEmpty())

		password.setText("secret")
		password.onEditorAction(EditorInfo.IME_ACTION_GO)
		assertEquals("", password.text.toString())
		password.onEditorAction(EditorInfo.IME_ACTION_GO)

		assertEquals(1, queued.size)
		queued.removeAt(0).run()
		assertEquals(listOf("alice"), session.submittedUsernames)
		assertTrue(session.submittedHomeservers.isEmpty())
	}

	@Test fun keyboardGoDoesNothingOnceSubmitIsHidden() {
		val session = FakeJoinSession()
		val (activity, _) = attachReadySetupActivity(session)
		assertEquals(View.GONE, activity.findViewById<Button>(R.id.matrixSubmit).visibility)
		activity.findViewById<EditText>(R.id.matrixHomeserver)
			.onEditorAction(EditorInfo.IME_ACTION_GO)
		activity.findViewById<EditText>(R.id.matrixPassword)
			.onEditorAction(EditorInfo.IME_ACTION_GO)
		shadowOf(Looper.getMainLooper()).idle()
		assertTrue(session.submittedHomeservers.isEmpty())
		assertTrue(session.submittedUsernames.isEmpty())
	}

	@Test fun keyboardGoAndDoneConfirmIdentifierOnceAndNotWhileBusy() {
		for (action in listOf(EditorInfo.IME_ACTION_GO, EditorInfo.IME_ACTION_DONE)) {
			for (identifier in listOf(
				"#general:example.org",
				"!room123:example.org",
				"@alice:example.org",
			)) {
				val session = FakeJoinSession()
				val queued = mutableListOf<Runnable>()
				val (activity, _) = attachReadySetupActivity(session, Executor { queued.add(it) })
				queued.removeAt(0).run()
				shadowOf(Looper.getMainLooper()).idle()
				val input = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
				assertEquals(EditorInfo.IME_ACTION_GO, input.imeOptions)
				input.setText(identifier)
				val direct = identifier.startsWith("@")
				val shownDialog = {
					if (direct) shownDirectChatDialog(activity) else shownJoinDialog(activity)
				}

				input.onEditorAction(action)
				val dialog = requireNotNull(shownDialog())
				input.onEditorAction(action)
				assertTrue(dialog === shownDialog())
				assertTrue(queued.isEmpty())

				dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
				shadowOf(Looper.getMainLooper()).idle()
				assertFalse(activity.findViewById<Button>(R.id.matrixJoinRoom).isEnabled)
				input.onEditorAction(action)
				shadowOf(Looper.getMainLooper()).idle()
				assertNull(shownDialog())
				assertEquals(1, queued.size)
				queued.removeAt(0).run()
				assertEquals(
					listOf(identifier),
					if (direct) session.executedDirectChats else session.executedJoins,
				)
			}
		}
	}

	@Test fun keyboardGoDoesNothingWhileJoinRoomIsHidden() {
		val session = FakeJoinSession()
		session.current = Snapshot(MatrixAuthState.HOMESERVER_ENTRY, RecoverableErrorDetail.NONE)
		val (activity, _) = attachReadySetupActivity(session)
		val input = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
		input.setText("#general:example.org")
		input.onEditorAction(EditorInfo.IME_ACTION_GO)
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shownJoinDialog(activity))
		assertNull(input.error)
	}

	@Test fun thrownRetryDoesNotRepeatStaleDiscoveryError() {
		val session = FakeJoinSession()
		session.current = Snapshot(
			MatrixAuthState.RECOVERABLE_ERROR,
			RecoverableErrorDetail.HOMESERVER_DISCOVERY_FAILED,
		)
		session.failSubmit = true
		val (activity, _) = attachReadySetupActivity(session)
		activity.findViewById<Button>(R.id.matrixSubmit).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(
			activity.getString(R.string.matrix_setup_failed),
			activity.findViewById<TextView>(R.id.matrixStatus).text.toString(),
		)
	}

	@Test fun roomJoinConfirmsTrimmedAliasAndRoomIdOnce() {
		val session = FakeJoinSession()
		val (activity, _) = attachReadySetupActivity(session)
		val roomInput = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
		val joinButton = activity.findViewById<Button>(R.id.matrixJoinRoom)
		val status = activity.findViewById<TextView>(R.id.matrixStatus)

		roomInput.setText("  #general:example.org  ")
		joinButton.performClick()
		val aliasDialog = requireNotNull(shownJoinDialog(activity))
		assertNull(shownDirectChatDialog(activity))
		assertEquals(
			"Join room alias #general:example.org?",
			aliasDialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
		assertTrue(session.preparedJoins.isEmpty())
		aliasDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shownJoinDialog(activity))
		assertTrue(session.preparedJoins.isEmpty())
		assertTrue(session.executedJoins.isEmpty())
		assertEquals("  #general:example.org  ", roomInput.text.toString())

		roomInput.setText("  !room123:example.org  ")
		joinButton.performClick()
		val roomIdDialog = requireNotNull(shownJoinDialog(activity))
		assertNull(shownDirectChatDialog(activity))
		assertEquals(
			"Join room ID !room123:example.org?",
			roomIdDialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
		joinButton.performClick()
		assertTrue(session.preparedJoins.isEmpty())
		val confirmButton = roomIdDialog.getButton(AlertDialog.BUTTON_POSITIVE)
		confirmButton.performClick()
		confirmButton.performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shownJoinDialog(activity))
		assertEquals(listOf("!room123:example.org"), session.preparedJoins)
		assertEquals(listOf("!room123:example.org"), session.executedJoins)
		assertEquals(activity.getString(R.string.matrix_room_joined), status.text.toString())
	}

	@Test fun directChatConfirmsTrimmedUserIdOnceAndSupportsCancel() {
		val session = FakeJoinSession()
		val (activity, _) = attachReadySetupActivity(session)
		val roomInput = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
		val joinButton = activity.findViewById<Button>(R.id.matrixJoinRoom)

		roomInput.setText("  @alice:example.org  ")
		joinButton.performClick()
		val cancelDialog = requireNotNull(shownDirectChatDialog(activity))
		assertNull(shownJoinDialog(activity))
		assertEquals(
			"Start direct chat with @alice:example.org?",
			cancelDialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
		assertTrue(session.preparedDirectChats.isEmpty())
		assertTrue(session.executedDirectChats.isEmpty())
		cancelDialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shownDirectChatDialog(activity))
		assertTrue(session.preparedDirectChats.isEmpty())
		assertTrue(session.executedDirectChats.isEmpty())
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals("  @alice:example.org  ", roomInput.text.toString())

		joinButton.performClick()
		val confirmDialog = requireNotNull(shownDirectChatDialog(activity))
		joinButton.performClick()
		assertTrue(session.preparedDirectChats.isEmpty())
		val confirmButton = confirmDialog.getButton(AlertDialog.BUTTON_POSITIVE)
		assertEquals(
			activity.getString(R.string.matrix_start_direct_chat),
			confirmButton.text.toString(),
		)
		confirmButton.performClick()
		confirmButton.performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shownDirectChatDialog(activity))
		assertEquals(listOf("@alice:example.org"), session.preparedDirectChats)
		assertEquals(listOf("@alice:example.org"), session.executedDirectChats)
		assertTrue(session.executedJoins.isEmpty())
		assertEquals("", roomInput.text.toString())
		val launched = shadowOf(activity).nextStartedActivity
		assertNotNull(launched)
		assertEquals(ConnectorConversationActivity::class.java.name, launched.component?.className)
		assertEquals(
			ConnectorSources.MATRIX_ID,
			launched.getStringExtra(ConnectorConversationActivity.SOURCE_ID),
		)
		assertEquals(
			"!dm:example.org",
			launched.getStringExtra(ConnectorConversationActivity.THREAD_ID),
		)
	}

	@Test fun malformedDirectChatInputsBypassConfirmationAndSignOutDismissesDialog() {
		val session = FakeJoinSession()
		val (activity, model) = attachReadySetupActivity(session)
		val roomInput = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
		val joinButton = activity.findViewById<Button>(R.id.matrixJoinRoom)

		for (invalid in listOf(
			"@bad",
			"@",
			"@:",
			"@bad:",
			"@:example.org",
			"@a b:example.org",
			"@alice:ex ample.org",
		)) {
			assertRejectedIdentifier(activity, model, invalid)
		}
		assertTrue(session.preparedDirectChats.isEmpty())
		assertTrue(session.executedDirectChats.isEmpty())
		assertTrue(isDirectChatUserId("@alice.test:example.org:8448"))

		roomInput.setText("@alice:example.org")
		assertNull(roomInput.error)
		joinButton.performClick()
		assertNotNull(shownDirectChatDialog(activity))
		model.logout(true)
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shownDirectChatDialog(activity))
		activity.confirmDirectChat("@alice:example.org")
		assertTrue(session.preparedDirectChats.isEmpty())
	}

	private fun assertRejectedIdentifier(
		activity: MatrixSetupActivity,
		model: MatrixSetupViewModel,
		identifier: String,
	) {
		val input = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
		input.setText(identifier)
		val before = model.state.value
		activity.findViewById<Button>(R.id.matrixJoinRoom).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shownJoinDialog(activity))
		assertNull(shownDirectChatDialog(activity))
		assertEquals(
			activity.getString(R.string.matrix_invalid_room_identifier),
			input.error?.toString(),
		)
		assertEquals(before, model.state.value)
	}

	@Test fun matrixToLinksParseToRoomAliasRoomIdOrUser() {
		val prefix = "https://matrix.to/#/"
		for ((link, expected) in listOf(
			"$prefix#room:example.org" to "#room:example.org",
			"$prefix%23room%3Aexample.org" to "#room:example.org",
			"$prefix!abc:example.org?via=example.org&via=other.test" to "!abc:example.org",
			"$prefix!abc:example.org/\$event:example.org?via=example.org" to "!abc:example.org",
			"$prefix%21abc%3Aexample.org/%24ev%2Fent" to "!abc:example.org",
			"$prefix@alice:example.org:8448" to "@alice:example.org:8448",
			"$prefix%40a+b%2Fc%3Aexample.org" to "@a+b/c:example.org",
			"$prefix%23caf%C3%A9%3Aexample.org/" to "#café:example.org",
			"HTTP://Matrix.To/#/#room:example.org" to "#room:example.org",
		)) {
			assertEquals(link, expected, matrixToIdentifier(link))
		}
	}

	@Test fun matrixToParsingRejectsLookAlikesAndUnusableTargets() {
		val target = "#/#room:example.org"
		for (input in listOf(
			"#room:example.org",
			"@alice:example.org",
			"https://matrix.to.example.org/$target",
			"https://notmatrix.to/$target",
			"https://matrixxto/$target",
			"https://matrix.to@example.org/$target",
			"https://user@matrix.to/$target",
			"https://example.org/https://matrix.to/$target",
			"ftp://matrix.to/$target",
			"https://matrix.to/room",
			"https://matrix.to/#/",
			"https://matrix.to/#/?via=example.org",
			"https://matrix.to/#/\$event:example.org",
			"https://matrix.to/#/%2Bgroup%3Aexample.org",
			"https://matrix.to/#/%23room",
			"https://matrix.to/#/%23room%3",
			"https://matrix.to/#/%23ro%20om%3Aexample.org",
			"https://matrix.to/#/%23room%E2%80%AE%3Aexample.org",
			"https://matrix.to/#/%23room%FF%3Aexample.org",
		)) {
			assertNull(input, matrixToIdentifier(input))
		}
	}

	@Test fun pastedMatrixToLinksContinueToTheExistingConfirmations() {
		val session = FakeJoinSession()
		val (activity, model) = attachReadySetupActivity(session)
		val input = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
		val join = activity.findViewById<Button>(R.id.matrixJoinRoom)

		assertRejectedIdentifier(activity, model, "https://example.org/#/#room:example.org")

		input.setText(" https://matrix.to/#/%23room%3Aexample.org?via=example.org ")
		join.performClick()
		val roomDialog = requireNotNull(shownJoinDialog(activity))
		assertEquals(
			activity.getString(R.string.matrix_join_room_confirm_alias, "#room:example.org"),
			roomDialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
		assertTrue(session.preparedJoins.isEmpty())
		roomDialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(listOf("#room:example.org"), session.preparedJoins)

		input.setText("https://matrix.to/#/@alice:example.org")
		join.performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertNotNull(shownDirectChatDialog(activity))
	}

	@Test fun invalidRoomInputsSkipConfirmationAndSignOutDismissesOpenJoinDialog() {
		val session = FakeJoinSession()
		val (activity, model) = attachReadySetupActivity(session)
		val roomInput = activity.findViewById<EditText>(R.id.matrixRoomIdentifier)
		val joinButton = activity.findViewById<Button>(R.id.matrixJoinRoom)

		for (invalid in listOf(
			"",
			"   ",
			"room",
			"#missingserver",
			"!",
			"#",
			"!a b:example.org",
		)) {
			assertRejectedIdentifier(activity, model, invalid)
		}
		assertTrue(session.preparedJoins.isEmpty())

		roomInput.setText("#general:example.org")
		assertNull(roomInput.error)
		joinButton.performClick()
		assertNotNull(shownJoinDialog(activity))
		model.logout(true)
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shownJoinDialog(activity))
		activity.confirmJoinRoom("#general:example.org")
		assertTrue(session.preparedJoins.isEmpty())
	}
}
