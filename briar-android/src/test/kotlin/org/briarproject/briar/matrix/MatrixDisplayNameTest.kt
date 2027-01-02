package org.briarproject.briar.matrix

import android.app.Application
import android.os.Looper
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.matrix.MatrixSetupActivity
import org.briarproject.briar.android.matrix.MatrixSetupState
import org.briarproject.briar.android.matrix.MatrixSetupViewModel
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.ErrorKind
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import java.util.concurrent.RejectedExecutionException
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixDisplayNameTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()
	private val session = MatrixAuthSessionImpl(
		object : MatrixHomeserverDiscoveryClient {
			override fun discover(serverName: String) =
				MatrixHomeserverDiscoveryClient.DiscoveryResult.Resolved("https://matrix.example.org")
		},
		client,
	)
	private val logged = StringBuilder()
	private val handler = object : Handler() {
		override fun publish(record: LogRecord) {
			logged.append(record.message).append(record.thrown?.message.orEmpty())
		}
		override fun flush() = Unit
		override fun close() = Unit
	}

	@After fun reset() {
		Logger.getLogger("").removeHandler(handler)
		client.close()
		FakeMatrixSdkState.reset()
	}

	private fun signIn() {
		session.start()
		session.submitHomeserver("example.org")
		session.submitCredentials("alice", "password")
	}

	@Test fun `only bounded single line names reach the SDK of the same session`() {
		assertNull(session.prepareDisplayNameChange("Alice"))
		signIn()
		for (name in listOf(" ", "x".repeat(101), "two\nlines", "two\u2028lines")) {
			assertNull(session.prepareDisplayNameChange(name))
		}
		assertTrue(session.prepareDisplayNameChange(" Alice ")!!())
		assertTrue(session.prepareDisplayNameChange("x".repeat(100))!!())
		val queued = session.prepareDisplayNameChange("Later")!!
		session.logout()
		assertFalse(queued())
		signIn()
		assertFalse(queued())
		assertEquals(listOf("Alice", "x".repeat(100)), FakeMatrixSdkState.displayNameWrites)
	}

	@Test fun `rejection echoing a token like name keeps the session`() {
		signIn()
		for (name in listOf("M_UNKNOWN_TOKEN", "M_MISSING_TOKEN")) {
			for (failure in listOf(
				ClientException.Generic("$name refused", name),
				ClientException.MatrixApi(ErrorKind.Forbidden, "M_FORBIDDEN", name, name),
			)) {
				FakeMatrixSdkState.setDisplayNameFailureToThrow = failure
				assertFalse(session.prepareDisplayNameChange(name)!!())
				assertEquals(MatrixAuthState.READY, session.getSnapshot().authState)
			}
		}
	}

	@Test fun `screen reports each result after rotation without logging the name`() {
		Logger.getLogger("").addHandler(handler)
		signIn()
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val queue = ArrayDeque<Runnable>()
		var reject = false
		val model = MatrixSetupViewModel(
			session,
			{ if (reject) throw RejectedExecutionException() else queue.add(it) },
			enabled = true,
		)
		fun screen(): MatrixSetupActivity {
			val activity = Robolectric.buildActivity(MatrixSetupActivity::class.java).get()
			activity.setTheme(R.style.BriarTheme)
			activity.bindSetupUi(model)
			model.state.observeForever {
				callInstanceMethod<Unit>(activity, "render", from(MatrixSetupState::class.java, it))
			}
			return activity
		}
		fun runQueued() {
			while (queue.isNotEmpty()) queue.removeFirst().run()
			shadowOf(Looper.getMainLooper()).idle()
		}
		val first = screen()
		model.start()
		runQueued()
		val name = first.findViewById<EditText>(R.id.matrixDisplayName)
		val change = first.findViewById<Button>(R.id.matrixChangeDisplayName)
		change.performClick()
		assertNotNull(name.error)
		assertTrue(queue.isEmpty())

		name.setText("Secret Name")
		change.performClick()
		assertFalse(change.isEnabled)
		model.changeDisplayName("Secret Name")
		assertEquals(1, queue.size)
		val rotated = screen()
		runQueued()
		fun status(activity: MatrixSetupActivity) =
			activity.findViewById<TextView>(R.id.matrixStatus).text.toString()
		assertEquals(app.getString(R.string.matrix_display_name_changed), status(rotated))

		reject = true
		model.changeDisplayName("Secret Name")
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(app.getString(R.string.matrix_display_name_failed), status(rotated))
		reject = false

		FakeMatrixSdkState.setDisplayNameFailureToThrow =
			ClientException.Generic("Secret Name refused", "Secret Name")
		model.changeDisplayName("Secret Name")
		runQueued()
		assertEquals(app.getString(R.string.matrix_display_name_failed), status(rotated))

		FakeMatrixSdkState.setDisplayNameFailureToThrow = ClientException.MatrixApi(
			ErrorKind.UnknownToken, "M_UNKNOWN_TOKEN", "Secret Name", "Secret Name",
		)
		model.changeDisplayName("Secret Name")
		runQueued()
		assertEquals(
			RecoverableErrorDetail.SESSION_EXPIRED,
			model.state.value!!.snapshot!!.errorDetail,
		)
		assertEquals(app.getString(R.string.matrix_session_expired), status(rotated))
		assertEquals(View.GONE, rotated.findViewById<View>(R.id.matrixDisplayName).visibility)
		assertEquals(View.GONE, rotated.findViewById<View>(R.id.matrixChangeDisplayName).visibility)
		assertEquals("", name.text.toString())
		assertFalse(logged.contains("Secret Name"))
	}
}
