package org.briarproject.briar.android.matrix

import android.app.Application
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.AndroidComponent
import org.briarproject.briar.android.BriarApplication
import org.briarproject.bramble.BrambleAppComponent
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.mockito.Mockito.RETURNS_DEEP_STUBS
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.mockito.Mockito.verify
import org.briarproject.briar.android.connector.ConnectorConversationActivity
import org.briarproject.briar.android.connector.ConnectorDraftStore
import org.briarproject.briar.android.navdrawer.NavDrawerActivity
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorRegistry
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixShareTargetActivityTest {
	private class FakeConnector(
		var authorized: Boolean = true,
		var threads: List<ConnectorThread> = emptyList(),
		var failing: Boolean = false,
	) : ReadOnlyConnector {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = authorized
		override fun getRecentThreads(limit: Int): List<ConnectorThread> {
			check(!failing)
			return threads
		}
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())
	}

	private val connector = FakeConnector()
	private val application: Application get() = RuntimeEnvironment.getApplication()

	@Before
	@After
	fun cleanUp() = ConnectorDraftStore.clearAll()

	private fun room(id: String, title: String, invited: Boolean = false) = ConnectorThread(
		ConnectorSources.MATRIX,
		id,
		title,
		0,
		"",
		false,
		ConnectorMessageType.TEXT,
		isInvited = invited,
	)

	private fun share(text: String? = "https://example.org") =
		Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

	/** Shows the target without `onCreate()`, which needs the real application's Dagger graph. */
	private fun show(
		intent: Intent = share(),
		enabled: Boolean = true,
		executor: Executor = Executor { it.run() },
	): MatrixShareTargetActivity {
		Localizer.initialize(application.getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, intent).get()
		activity.setTheme(R.style.BriarTheme)
		activity.connectorRegistry = object : ConnectorRegistry {
			override val connectors = listOf(connector)
		}
		activity.ioExecutor = executor
		activity.showShareTarget(enabled)
		shadowOf(activity.mainLooper).idle()
		return activity
	}

	private fun status(activity: MatrixShareTargetActivity) =
		activity.findViewById<TextView>(R.id.matrixShareStatus).text.toString()

	private fun retry(activity: MatrixShareTargetActivity) =
		activity.findViewById<Button>(R.id.matrixShareRetry)

	private fun rooms(activity: MatrixShareTargetActivity) =
		activity.findViewById<ListView>(R.id.matrixShareRooms)

	private fun confirmMessage(activity: MatrixShareTargetActivity): String {
		val dialog = activity.getActiveConfirmDialog()
		assertNotNull(dialog)
		return dialog!!.findViewById<TextView>(android.R.id.message)!!.text.toString()
	}

	private fun confirmSelectedRoom(activity: MatrixShareTargetActivity) {
		val dialog = activity.getActiveConfirmDialog()
		assertNotNull(dialog)
		dialog!!.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		shadowOf(activity.mainLooper).idle()
	}

	class LifecycleApplication :
		Application(),
		BriarApplication {
		val component = mock(AndroidComponent::class.java, RETURNS_DEEP_STUBS)
		override fun getApplicationComponent() = component
		override fun getBrambleAppComponent() = mock(BrambleAppComponent::class.java)
		override fun getDefaultSharedPreferences() = getSharedPreferences("test", 0)
		override fun isRunningInBackground() = false
		override fun isInstrumentationTest() = true
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun normalLifecycleInjectsInheritedDependencies() {
		val app = application as LifecycleApplication
		Localizer.initialize(app.defaultSharedPreferences)
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val controller = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, share())
		controller.get().setTheme(R.style.BriarTheme)
		controller.create().start().resume().visible()
		shadowOf(controller.get().mainLooper).idle()
		verify(app.component.lockManager()).onActivityStart()
		if (BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			assertEquals(app.getString(R.string.matrix_share_no_rooms), status(controller.get()))
			assertNull(shadowOf(app).nextStartedActivity)
		} else {
			assertTrue(controller.get().isFinishing)
		}
		controller.pause().stop().destroy()
		verify(app.component.lockManager()).onActivityStop()
	}

	@Test fun disabledBuildFinishesWithoutShowingRoomsOrTouchingDrafts() {
		connector.threads = listOf(room("!a:example.org", "Room A"))
		val activity = show(enabled = false)
		assertTrue(activity.isFinishing)
		assertNull(activity.findViewById<ListView>(R.id.matrixShareRooms))
		assertNull(shadowOf(application).nextStartedActivity)
	}

	@Test fun manifestTargetIsHiddenUnlessTheConnectorIsBuiltIn() {
		assertEquals(
			BuildConfig.MATRIX_CONNECTOR_ENABLED,
			application.resources.getBoolean(R.bool.matrix_connector_enabled),
		)
		val info = application.packageManager.getActivityInfo(
			ComponentName(application, MatrixShareTargetActivity::class.java),
			PackageManager.MATCH_DISABLED_COMPONENTS,
		)
		assertEquals(BuildConfig.MATRIX_CONNECTOR_ENABLED, info.enabled)
	}

	@Test fun briarAddContactShareFilterIsUntouched() {
		val handlers = application.packageManager
			.queryIntentActivities(share().setPackage(application.packageName), 0)
			.map { it.activityInfo.name }
		assertTrue(NavDrawerActivity::class.java.name in handlers)
		assertEquals(
			BuildConfig.MATRIX_CONNECTOR_ENABLED,
			MatrixShareTargetActivity::class.java.name in handlers,
		)
	}

	@Test fun nonTextOrEmptyShareFinishes() {
		assertTrue(show(share(text = " ")).isFinishing)
		assertTrue(show(share().setType("image/png")).isFinishing)
		assertTrue(show(Intent(Intent.ACTION_VIEW)).isFinishing)
	}

	@Test fun signedOutShowsGuidanceAndNoRooms() {
		connector.authorized = false
		connector.threads = listOf(room("!a:example.org", "Room A"))
		val activity = show()
		assertFalse(activity.isFinishing)
		assertEquals(application.getString(R.string.matrix_share_signed_out), status(activity))
		assertEquals(0, rooms(activity).adapter.count)
		assertEquals(View.GONE, retry(activity).visibility)
	}

	@Test fun emptyRoomListHidesRetry() {
		val activity = show()
		assertEquals(application.getString(R.string.matrix_share_no_rooms), status(activity))
		assertEquals(View.GONE, retry(activity).visibility)
	}

	@Test fun retryRecoversRoomsAndPreservesSharedDraftWithoutOverlappingLoads() {
		val tasks = mutableListOf<Runnable>()
		connector.failing = true
		val activity = show(executor = Executor { tasks.add(it) })
		assertEquals(application.getString(R.string.matrix_share_loading), status(activity))
		tasks.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(application.getString(R.string.matrix_share_failed), status(activity))
		assertEquals(View.VISIBLE, retry(activity).visibility)

		connector.failing = false
		connector.threads = listOf(room("!recovered:example.org", "Recovered"))
		retry(activity).performClick()
		assertEquals(application.getString(R.string.matrix_share_loading), status(activity))
		assertEquals(View.GONE, retry(activity).visibility)
		assertFalse(retry(activity).isEnabled)
		retry(activity).performClick()
		assertEquals(1, tasks.size)
		tasks.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(application.getString(R.string.matrix_share_choose_room), status(activity))
		assertEquals(View.GONE, retry(activity).visibility)
		assertEquals("Recovered", rooms(activity).adapter.getItem(0))
		shadowOf(rooms(activity)).performItemClick(0)
		confirmSelectedRoom(activity)
		val started = shadowOf(application).nextStartedActivity
		assertEquals(
			"!recovered:example.org",
			started.getStringExtra(ConnectorConversationActivity.THREAD_ID),
		)
		assertEquals(
			"https://example.org",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!recovered:example.org"),
		)
	}

	@Test fun rejectedLoadCanRetryAndPreservesSharedDraft() {
		var rejecting = true
		connector.threads = listOf(room("!recovered:example.org", "Recovered"))
		val activity = show(
			executor = Executor {
				if (rejecting) throw RejectedExecutionException()
				it.run()
			},
		)
		assertEquals(application.getString(R.string.matrix_share_failed), status(activity))
		assertEquals(View.VISIBLE, retry(activity).visibility)
		assertTrue(retry(activity).isEnabled)

		rejecting = false
		retry(activity).performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals(application.getString(R.string.matrix_share_choose_room), status(activity))
		assertEquals("Recovered", rooms(activity).adapter.getItem(0))
		shadowOf(rooms(activity)).performItemClick(0)
		confirmSelectedRoom(activity)
		assertEquals(
			"https://example.org",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!recovered:example.org"),
		)
	}

	@Test fun chosenRoomOpensWithTheSharedTextAsDraftAndInvitesAreNotOffered() {
		connector.threads = listOf(
			room("!invite:example.org", "Invite", invited = true),
			room("!a:example.org", "Room A"),
			room("!b:example.org", "Room B"),
		)
		val activity = show()
		val list = rooms(activity)
		assertEquals(
			listOf("Room A", "Room B"),
			(0 until list.adapter.count).map {
				list.adapter.getItem(it)
			},
		)
		assertNull(shadowOf(application).nextStartedActivity)

		shadowOf(list).performItemClick(1)
		assertNull(shadowOf(application).nextStartedActivity)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!b:example.org"))
		assertFalse(activity.isFinishing)
		assertEquals(
			"${activity.getString(
				R.string.matrix_share_confirm_message,
				"Room B (!b:example.org)",
			)}\n\nhttps://example.org",
			confirmMessage(activity),
		)
		confirmSelectedRoom(activity)

		val started = shadowOf(application).nextStartedActivity
		assertEquals(ConnectorConversationActivity::class.java.name, started.component!!.className)
		assertEquals(
			ConnectorSources.MATRIX_ID,
			started.getStringExtra(ConnectorConversationActivity.SOURCE_ID),
		)
		assertEquals("!b:example.org", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
		assertEquals("Room B", started.getStringExtra(ConnectorConversationActivity.THREAD_TITLE))
		assertEquals(
			"https://example.org",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!b:example.org"),
		)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"))
		assertTrue(activity.isFinishing)
	}

	@Test fun roomLabelsDisambiguateDuplicatesAndBlankTitles() {
		connector.threads = listOf(
			room("!blank:example.org", "  "),
			room("!a:example.org", "General"),
			room("!b:example.org", "General"),
			room("!unique:example.org", "Unique"),
		)
		val activity = show()
		val list = rooms(activity)
		assertEquals(
			listOf(
				"!blank:example.org",
				"General (!a:example.org)",
				"General (!b:example.org)",
				"Unique",
			),
			(0 until list.adapter.count).map { list.adapter.getItem(it) },
		)
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!b:example.org", "Existing")
		shadowOf(list).performItemClick(2)
		confirmSelectedRoom(activity)
		val started = shadowOf(application).nextStartedActivity
		assertEquals("!b:example.org", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
		assertEquals("General", started.getStringExtra(ConnectorConversationActivity.THREAD_TITLE))
		assertEquals(
			"Existing\nhttps://example.org",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!b:example.org"),
		)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"))
	}

	@Test fun filteringUsesLoadedLabelsAndIdsAndKeepsTheSelectedDestination() {
		connector.threads = listOf(
			room("!a:example.org", "General"),
			room("!hidden:example.org", "News"),
			room("!b:example.org", "General"),
		)
		val activity = show()
		val list = rooms(activity)
		val filter = activity.findViewById<EditText>(R.id.matrixShareFilter)
		fun labels() = (0 until list.count).map { list.getItemAtPosition(it) }

		val original = labels()
		connector.threads = emptyList()
		filter.setText("missing")
		assertEquals(0, list.count)
		assertEquals(activity.getString(R.string.matrix_share_no_matches), status(activity))
		filter.setText("EW")
		assertEquals(listOf("News"), labels())
		filter.setText("!hidden")
		assertEquals(listOf("News"), labels())
		filter.setText("!b:")
		assertEquals(listOf("General (!b:example.org)"), labels())
		activity.findViewById<Button>(R.id.matrixShareClear).performClick()
		assertEquals("", filter.text.toString())
		assertEquals(original, labels())
		assertEquals(activity.getString(R.string.matrix_share_choose_room), status(activity))

		filter.setText("!b:")
		shadowOf(list).performItemClick(0)
		confirmSelectedRoom(activity)
		val started = shadowOf(application).nextStartedActivity
		assertEquals("!b:example.org", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
	}

	@Test fun sharedTextIsAppendedToAnExistingDraft() {
		connector.threads = listOf(room("!a:example.org", "Room A"))
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!a:example.org", "See this:")
		val activity = show()
		shadowOf(rooms(activity)).performItemClick(0)
		confirmSelectedRoom(activity)
		assertEquals(
			"See this:\nhttps://example.org",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"),
		)
	}

	@Test fun cancelAndReselectDuplicateLabelConfirmsFullIdAndUnchangedBodyOnce() {
		connector.threads = listOf(
			room("!first:example.org", "General"),
			room("!second:example.org", "General"),
		)
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!first:example.org", "Keep")
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!second:example.org", "Existing")
		val prefix = "<b>" + "x".repeat(156) + "🌊"
		val body = prefix + "hidden tail"
		val activity = show(share(body))
		val list = rooms(activity)

		shadowOf(list).performItemClick(0)
		val firstDialog = activity.getActiveConfirmDialog()!!
		assertEquals(
			"${activity.getString(
				R.string.matrix_share_confirm_message,
				"General (!first:example.org)",
			)}\n\n$prefix…",
			confirmMessage(activity),
		)
		firstDialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		shadowOf(activity.mainLooper).idle()
		assertNull(activity.getActiveConfirmDialog())
		assertNull(shadowOf(application).nextStartedActivity)
		assertFalse(activity.isFinishing)
		assertEquals(
			"Keep",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!first:example.org"),
		)
		assertEquals(
			"Existing",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!second:example.org"),
		)

		shadowOf(list).performItemClick(0)
		activity.getActiveConfirmDialog()!!.cancel()
		shadowOf(activity.mainLooper).idle()
		assertNull(activity.getActiveConfirmDialog())
		assertNull(shadowOf(application).nextStartedActivity)

		shadowOf(list).performItemClick(1)
		val secondDialog = activity.getActiveConfirmDialog()!!
		assertEquals(
			"${activity.getString(
				R.string.matrix_share_confirm_message,
				"General (!second:example.org)",
			)}\n\n$prefix…",
			confirmMessage(activity),
		)
		val confirm = secondDialog.getButton(DialogInterface.BUTTON_POSITIVE)
		confirm.performClick()
		confirm.performClick()
		shadowOf(activity.mainLooper).idle()

		val started = shadowOf(application).nextStartedActivity
		assertEquals(
			"!second:example.org",
			started.getStringExtra(ConnectorConversationActivity.THREAD_ID),
		)
		assertEquals("General", started.getStringExtra(ConnectorConversationActivity.THREAD_TITLE))
		assertEquals(
			"Keep",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!first:example.org"),
		)
		assertEquals(
			"Existing\n$body",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!second:example.org"),
		)
		assertNull(activity.getActiveConfirmDialog())
		assertTrue(activity.isFinishing)
	}

	@Test fun invisibleTitlesUseRoomIdsAndKeepTheSelectedRoomsDraft() {
		connector.threads = listOf(
			room("!invisible:example.org", "\u200B\u200D\uFEFF"),
			room("!space:example.org", " \t\u00A0"),
			room("!control:example.org", "\u0000\uD800"),
			room("!emoji:example.org", "🏠"),
			room("!visible:example.org", "\u200BRoom"),
		)
		val activity = show()
		val list = rooms(activity)
		assertEquals(
			listOf(
				"!invisible:example.org",
				"!space:example.org",
				"!control:example.org",
				"🏠",
				"\u200BRoom",
			),
			(0 until list.adapter.count).map { list.adapter.getItem(it) },
		)
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!invisible:example.org", "Existing")
		shadowOf(list).performItemClick(0)
		assertEquals(
			"${activity.getString(
				R.string.matrix_share_confirm_message,
				"!invisible:example.org",
			)}\n\nhttps://example.org",
			confirmMessage(activity),
		)
		confirmSelectedRoom(activity)
		val started = shadowOf(application).nextStartedActivity
		assertEquals(
			"!invisible:example.org",
			started.getStringExtra(ConnectorConversationActivity.THREAD_ID),
		)
		assertEquals(
			"\u200B\u200D\uFEFF",
			started.getStringExtra(ConnectorConversationActivity.THREAD_TITLE),
		)
		assertEquals(
			"Existing\nhttps://example.org",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!invisible:example.org"),
		)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!space:example.org"))
	}
}
