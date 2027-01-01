package org.briarproject.briar.android.matrix

import android.app.Application
import android.os.Looper
import android.view.View
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient
import org.briarproject.briar.matrix.MatrixAuthSessionImpl
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import org.robolectric.util.ReflectionHelpers.callInstanceMethod

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixRecoveryKeyTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()
	private val session = MatrixAuthSessionImpl(
		object : MatrixHomeserverDiscoveryClient {
			override fun discover(serverName: String) =
				MatrixHomeserverDiscoveryClient.DiscoveryResult.Resolved("https://matrix.example.org")
		},
		client,
	)
	private val queue = ArrayDeque<Runnable>()
	private val model = MatrixSetupViewModel(session, { queue.add(it) }, enabled = true)

	@Before fun signIn() {
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		Localizer.initialize(app.getSharedPreferences("test", 0))
		session.start()
		session.submitHomeserver("example.org")
		session.submitCredentials("alice", "password")
	}

	@After fun reset() {
		client.close()
		FakeMatrixSdkState.reset()
	}

	private fun runQueued() {
		while (queue.isNotEmpty()) queue.removeFirst().run()
		shadowOf(Looper.getMainLooper()).idle()
	}

	private fun screen(): MatrixSetupActivity {
		val activity = Robolectric.buildActivity(MatrixSetupActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		activity.bindSetupUi(model)
		model.state.observeForever {
			callInstanceMethod<Unit>(activity, "render", from(MatrixSetupState::class.java, it))
		}
		model.start()
		runQueued()
		return activity
	}

	private fun MatrixSetupActivity.key() = findViewById<EditText>(R.id.matrixRecoveryKey)
	private fun MatrixSetupActivity.button() = findViewById<Button>(R.id.matrixRecoverKeys)
	private fun MatrixSetupActivity.status() =
		findViewById<TextView>(R.id.matrixStatus).text.toString()

	@Test fun `padded key is sent once trimmed and never kept`() {
		val activity = screen()
		assertTrue(activity.window.attributes.flags and FLAG_SECURE != 0)
		assertFalse(activity.key().isSaveEnabled) // so recreation starts with an empty field
		assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO, activity.key().importantForAutofill)
		activity.key().setText("   ")
		activity.button().performClick()
		assertEquals(
			activity.getString(R.string.matrix_recovery_key_required),
			activity.key().error.toString(),
		)
		assertNull(session.prepareKeyRecovery("   "))
		assertTrue(queue.isEmpty())
		activity.key().setText("  EsTc 1234 abcd \n")
		activity.button().performClick()
		assertEquals("", activity.key().text.toString())
		assertFalse(activity.button().isEnabled)
		model.recoverKeys("EsTc 1234 abcd")
		assertEquals(1, queue.size)
		runQueued()
		assertEquals(listOf("EsTc 1234 abcd"), FakeMatrixSdkState.recoveryKeys)
		assertEquals(activity.getString(R.string.matrix_recovery_succeeded), activity.status())
		assertFalse(model.state.value.toString().contains("EsTc"))
	}

	@Test fun `failure is generic and session loss leaves the signed in screen`() {
		val activity = screen()
		FakeMatrixSdkState.onRecover = { throw IllegalStateException("bad key wrong-key") }
		activity.key().setText("wrong-key")
		activity.button().performClick()
		runQueued()
		assertEquals(activity.getString(R.string.matrix_recovery_failed), activity.status())
		FakeMatrixSdkState.onRecover = { session.expireSession() }
		activity.key().setText("synthetic-key")
		activity.button().performClick()
		runQueued()
		assertEquals(activity.getString(R.string.matrix_session_expired), activity.status())
		assertEquals(View.GONE, activity.key().visibility)
	}
}
