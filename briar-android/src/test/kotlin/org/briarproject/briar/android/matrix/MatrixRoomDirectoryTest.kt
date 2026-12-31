package org.briarproject.briar.android.matrix

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.fragment.app.FragmentController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.savedstate.SavedStateRegistryController
import org.briarproject.bramble.api.system.Clock
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorRoomDirectory.Entry
import org.briarproject.briar.api.matrix.MatrixHomeserverDiscoveryClient
import org.briarproject.briar.matrix.MatrixAuthSessionImpl
import org.briarproject.briar.matrix.MatrixRoomConnector
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.PublicRoomJoinRule
import org.matrix.rustcomponents.sdk.RoomDescription
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.getField
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixRoomDirectoryTest {
	private val client = ReflectiveMatrixHomeserverDiscoveryClient()
	private val session = MatrixAuthSessionImpl(
		object : MatrixHomeserverDiscoveryClient {
			override fun discover(serverName: String) =
				MatrixHomeserverDiscoveryClient.DiscoveryResult.Resolved("https://matrix.example.org")
		},
		client,
	)
	private val connector =
		MatrixRoomConnector(client, session, client, client, mock(Clock::class.java))

	private var inBackground = false
	private var worker: Thread? = null
	private val main = Executor {
		val looper = Looper.getMainLooper()
		if (looper.isCurrentThread) it.run() else Handler(looper).post(it)
	}
	private val model = MatrixSetupViewModel(
		session,
		{ it.run() },
		true,
		main,
		prepareDirectorySearch = connector::prepareDirectorySearch,
		searchExecutor = { if (inBackground) worker = thread(block = it::run) else it.run() },
	)

	@After fun reset() {
		client.close()
		FakeMatrixSdkState.reset()
	}

	private fun signIn() {
		model.start()
		idle()
		model.submitHomeserver("example.org")
		idle()
		model.submitCredentials("alice", "password")
		idle()
	}

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private fun rooms() = model.directory.value!!.rooms

	@Test fun `searches one bounded page of rooms that can be joined`() {
		assertNull(connector.prepareDirectorySearch())
		signIn()
		FakeMatrixSdkState.directoryRooms = listOf(
			RoomDescription("!knock:example.org", joinRule = PublicRoomJoinRule.KNOCK),
			RoomDescription("!invite:example.org", joinRule = PublicRoomJoinRule.INVITE),
		) + (1..30).map { RoomDescription("!$it:example.org", joinedMembers = 3uL) }

		model.searchDirectory("  cats  ")

		assertEquals(listOf(Triple("cats", 20, null)), FakeMatrixSdkState.directorySearches)
		assertEquals((1..18).map { "!$it:example.org" }, rooms()!!.map { it.roomId })
		assertEquals(3L, rooms()!!.first().memberCount)
		assertTrue(FakeMatrixSdkState.directoryCancelCount > 0)
	}

	@Test fun `blank queries do not browse and no results differs from failure`() {
		signIn()
		model.searchDirectory("   ")
		assertTrue(FakeMatrixSdkState.directorySearches.isEmpty())

		model.searchDirectory("nothing")
		assertEquals(emptyList<Entry>(), rooms())

		FakeMatrixSdkState.directoryError = IllegalStateException("offline")
		model.searchDirectory("nothing")
		assertNull(rooms())
		assertEquals(false, model.directory.value!!.searching)
	}

	/** Leaves a "slow" search running on its own thread; the returned call finishes it. */
	private fun startSlowSearch(): () -> Unit {
		val running = CountDownLatch(1)
		val release = CountDownLatch(1)
		FakeMatrixSdkState.onDirectorySearch = {
			if (it == "slow") {
				running.countDown()
				release.await(10, TimeUnit.SECONDS)
			}
		}
		inBackground = true
		model.searchDirectory("slow")
		assertTrue(running.await(10, TimeUnit.SECONDS))
		inBackground = false
		return {
			release.countDown()
			worker!!.join(10_000)
			idle()
		}
	}

	@Test fun `a slow search delays nothing and cannot expire a newer session`() {
		signIn()
		val finishOld = startSlowSearch()
		model.searchDirectory("new")
		assertEquals(emptyList<Entry>(), rooms())
		model.joinRoom("#a:example.org")
		idle()
		assertEquals(1, FakeMatrixSdkState.joinCalls)
		finishOld()
		assertEquals("new", model.directory.value!!.query)

		val prepared = connector.prepareDirectorySearch()!!
		val finishLast = startSlowSearch()
		model.logout(true)
		idle()
		signIn()
		FakeMatrixSdkState.directoryError = ClientException.Generic("M_UNKNOWN_TOKEN", "expired")
		finishLast()
		assertEquals("READY", session.getSnapshot().authState.name)
		assertEquals(MatrixDirectoryState(), model.directory.value)
		assertNull(prepared.search("cats", 20))
	}

	@Test fun `a busy client does not block the thread that asks to search`() {
		signIn()
		inBackground = true
		val release = CountDownLatch(1)
		val holder = thread { synchronized(client) { release.await(10, TimeUnit.SECONDS) } }
		while (holder.state != Thread.State.TIMED_WAITING) Thread.sleep(1)
		model.searchDirectory("cats")
		assertEquals("waited for the client", Thread.State.TIMED_WAITING, holder.state)
		release.countDown()
		worker!!.join(10_000)
		idle()
		assertEquals(emptyList<Entry>(), rooms())
	}

	@Test fun `hostile listed text cannot add lines or hide the address`() {
		assertEquals("Safe room @a:b", directoryText(" Safe\n\troom\u2028\u202E @a:b\u0007"))
		assertNull(directoryText("\u200B\u202E "))
		assertEquals("a".repeat(100) + "…", directoryText("a".repeat(10_000)))
		val room = Entry("!id:example.org", "#ok:example.org", null, null, 1)
		assertEquals("#ok:example.org", directoryDestination(room))
		val spoofed = room.copy(alias = "#ok\u202E:example.org")
		assertEquals("!id:example.org", directoryDestination(spoofed))
		assertNull(directoryDestination(spoofed.copy(roomId = "not a room")))
	}

	@Test fun `results survive rotation and a tap asks before joining`() {
		signIn()
		val cats = RoomDescription("!a:example.org", "Cats\nAdmin", alias = "#cats:example.org")
		FakeMatrixSdkState.directoryRooms = listOf(cats)
		model.searchDirectory("cats")
		val app = RuntimeEnvironment.getApplication()
		app.setTheme(R.style.BriarTheme)
		Localizer.initialize(app.getSharedPreferences("test", 0))
		fun activity(): MatrixSetupActivity {
			val activity = Robolectric.buildActivity(MatrixSetupActivity::class.java).get()
			activity.setTheme(R.style.BriarTheme)
			getField<SavedStateRegistryController>(activity, "mSavedStateRegistryController")
				.performRestore(null)
			val fragments = getField<FragmentController>(activity, "mFragments")
			fragments.attachHost(null)
			fragments.dispatchCreate()
			fragments.dispatchActivityCreated()
			fragments.dispatchStart()
			fragments.dispatchResume()
			(activity.lifecycle as LifecycleRegistry).handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
			activity.bindSetupUi(model)
			idle()
			return activity
		}
		activity()
		val rotated = activity()

		val query = rotated.findViewById<android.widget.EditText>(R.id.matrixDirectoryQuery)
		assertEquals("cats", query.text.toString())
		val results = rotated.findViewById<android.widget.LinearLayout>(R.id.matrixDirectoryResults)
		assertEquals(1, results.childCount)
		val button = results.getChildAt(0) as android.widget.Button
		assertEquals("Cats Admin\n#cats:example.org\n1 member", button.text.toString())
		button.performClick()
		idle()
		val dialog = rotated.supportFragmentManager
			.findFragmentByTag(MatrixJoinRoomDialogFragment.TAG)
		assertEquals("#cats:example.org", dialog!!.requireArguments().getString("destination"))
		assertEquals(0, FakeMatrixSdkState.joinCalls)

		session.logout()
		model.searchDirectory("cats")
		idle()
		assertEquals(0, results.childCount)
		assertEquals("", query.text.toString())
	}
}
