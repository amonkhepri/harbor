package org.briarproject.briar.android.matrix

import android.app.Application
import android.os.Looper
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.EncryptionState
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.RoomPreset
import org.matrix.rustcomponents.sdk.RoomVisibility
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.ClassParameter.from
import org.robolectric.util.ReflectionHelpers.callInstanceMethod

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixCreateGroupTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()
	private val session = MatrixAuthSessionImpl(
		object : MatrixHomeserverDiscoveryClient {
			override fun discover(serverName: String) =
				MatrixHomeserverDiscoveryClient.DiscoveryResult.Resolved("https://matrix.example.org")
		},
		client,
	)

	@After fun reset() {
		client.close()
		FakeMatrixSdkState.reset()
	}

	private fun signIn() {
		session.start()
		session.submitHomeserver("example.org")
		session.submitCredentials("alice", "password")
	}

	@Test fun `group is private encrypted and only opened once encryption is confirmed`() {
		signIn()
		for (name in listOf(" ", "x".repeat(101))) assertNull(session.prepareCreateGroup(name))
		FakeMatrixSdkState.createRoomFails = true // stands in for offline and rate limit
		assertNull(session.prepareCreateGroup("Friends")!!())
		FakeMatrixSdkState.createRoomFails = false
		FakeMatrixSdkState.encryptionState = EncryptionState.UNKNOWN
		assertNull(session.prepareCreateGroup("Friends")!!())
		FakeMatrixSdkState.encryptionState = EncryptionState.ENCRYPTED
		assertEquals("!created:example.org", session.prepareCreateGroup(" Friends ")!!())
		val params = FakeMatrixSdkState.lastCreateRoomParameters!!
		assertEquals("Friends", params.name)
		assertEquals(true, params.isEncrypted)
		assertEquals(false, params.isDirect)
		assertEquals(RoomPreset.PRIVATE_CHAT, params.preset)
		assertEquals(true, params.visibility is RoomVisibility.Private)
		assertNull(params.invite)
		val queued = session.prepareCreateGroup("Later")!!
		session.logout()
		assertNull(queued())
		assertEquals(3, FakeMatrixSdkState.createRoomCalls)
	}

	@Test fun `button rejects blank name ignores double tap and opens the room`() {
		signIn()
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(MatrixSetupActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val queue = ArrayDeque<Runnable>()
		val model = MatrixSetupViewModel(session, { queue.add(it) }, enabled = true)
		activity.bindSetupUi(model)
		model.state.observeForever {
			callInstanceMethod<Unit>(activity, "render", from(MatrixSetupState::class.java, it))
		}
		fun runQueued() {
			while (queue.isNotEmpty()) queue.removeFirst().run()
			shadowOf(Looper.getMainLooper()).idle()
		}
		model.start()
		runQueued()
		val name = activity.findViewById<EditText>(R.id.matrixGroupName)
		val create = activity.findViewById<Button>(R.id.matrixCreateGroup)
		create.performClick()
		assertNotNull(name.error)
		FakeMatrixSdkState.encryptionState = EncryptionState.NOT_ENCRYPTED
		name.setText("Friends")
		create.performClick()
		runQueued()
		assertEquals(
			app.getString(R.string.matrix_group_failed),
			activity.findViewById<TextView>(R.id.matrixStatus).text.toString(),
		)
		assertNull(shadowOf(activity).nextStartedActivity)
		FakeMatrixSdkState.encryptionState = EncryptionState.ENCRYPTED
		create.performClick()
		model.createGroup("Friends")
		assertEquals(1, queue.size)
		runQueued()
		assertEquals(2, FakeMatrixSdkState.createRoomCalls)
		assertNotNull(shadowOf(activity).nextStartedActivity)
		assertEquals("", name.text.toString())
	}
}
