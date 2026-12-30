package org.briarproject.briar.android.matrix

import org.robolectric.shadows.ShadowContentResolver
import android.text.format.Formatter
import android.provider.OpenableColumns
import android.database.MatrixCursor
import android.content.ContentValues
import android.content.ContentProvider
import android.app.Application
import android.content.ComponentName
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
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
import org.briarproject.briar.android.connector.ConnectorRoomShortcut
import org.briarproject.briar.android.connector.RoomPinnedReceiver
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.argThat
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.never
import org.briarproject.briar.android.navdrawer.NavDrawerActivity
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorImageSender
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
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.RejectedExecutionException
import java.util.function.Supplier

private data class SentImage(
	val threadId: String,
	val bytes: List<Byte>,
	val fileName: String,
	val mimeType: String,
)

/** Synthetic image source; [open] may throw to stand in for a revoked grant. */
private class ImageProvider(
	private val open: () -> InputStream,
	private val application: Application,
) {
	val uri: Uri = Uri.parse("content://synthetic.images/1")

	fun register() = shadowOf(application.contentResolver)
		.registerInputStreamSupplier(uri, Supplier { open() })
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixShareTargetActivityTest {
	private class FakeConnector(
		var authorized: Boolean = true,
		var threads: List<ConnectorThread> = emptyList(),
		var failing: Boolean = false,
	) : ReadOnlyConnector,
		ConnectorImageSender,
		ConnectorFileSender {
		val sentFiles = mutableListOf<SentImage>()
		override fun prepareFileSend(threadId: String) =
			ConnectorFileSender.PreparedFileSend { bytes, fileName, mimeType ->
				sentFiles.add(SentImage(threadId, bytes.asList(), fileName, mimeType))
				sendResult && bytes.asList() != rejectedBytes
			}
		var threadLoads = 0
		var sendResult = true
		var rejectedBytes: List<Byte>? = null
		val sentImages = mutableListOf<SentImage>()
		override fun sendImage(
			threadId: String,
			bytes: ByteArray,
			fileName: String,
			mimeType: String,
		): Boolean {
			sentImages.add(SentImage(threadId, bytes.asList(), fileName, mimeType))
			return sendResult && bytes.asList() != rejectedBytes
		}
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = authorized
		override fun getRecentThreads(limit: Int): List<ConnectorThread> {
			threadLoads++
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

	private fun room(id: String, title: String, invited: Boolean = false, direct: Boolean? = null) =
		ConnectorThread(
			ConnectorSources.MATRIX,
			id,
			title,
			0,
			"",
			false,
			ConnectorMessageType.TEXT,
			isInvited = invited,
			isDirect = direct,
		)

	private fun share(text: String? = "https://example.org") =
		Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)

	/** Shows the target without `onCreate()`, which needs the real application's Dagger graph. */
	private fun show(
		intent: Intent = share(),
		enabled: Boolean = true,
		executor: Executor = Executor { it.run() },
		savedInstanceState: Bundle? = null,
	): MatrixShareTargetActivity {
		Localizer.initialize(application.getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, intent).get()
		activity.setTheme(R.style.BriarTheme)
		activity.connectorRegistry = object : ConnectorRegistry {
			override val connectors = listOf(connector)
		}
		activity.ioExecutor = executor
		activity.showShareTarget(enabled, savedInstanceState)
		shadowOf(activity.mainLooper).idle()
		return activity
	}

	private fun saveSelection(activity: MatrixShareTargetActivity): Bundle =
		Bundle().also(activity::saveShareSelection)

	private fun status(activity: MatrixShareTargetActivity) =
		activity.findViewById<TextView>(R.id.matrixShareStatus).text.toString()

	private fun retry(activity: MatrixShareTargetActivity) =
		activity.findViewById<Button>(R.id.matrixShareRetry)

	private fun rooms(activity: MatrixShareTargetActivity) =
		activity.findViewById<ListView>(R.id.matrixShareRooms)

	private fun serverFilter(activity: MatrixShareTargetActivity) =
		activity.findViewById<Spinner>(R.id.matrixShareServerFilter)

	private fun serverFilterLabel(activity: MatrixShareTargetActivity) =
		activity.findViewById<TextView>(R.id.matrixShareServerFilterLabel)

	private fun roomCount(activity: MatrixShareTargetActivity) =
		activity.findViewById<TextView>(R.id.matrixShareRoomCount)

	private fun roomLimitNote(activity: MatrixShareTargetActivity) =
		activity.findViewById<TextView>(R.id.matrixShareRoomLimitNote)

	private fun kindFilter(activity: MatrixShareTargetActivity) =
		activity.findViewById<Spinner>(R.id.matrixShareKindFilter)

	private fun selectServer(activity: MatrixShareTargetActivity, server: String) =
		selectOption(activity, serverFilter(activity), server)

	private fun selectKind(activity: MatrixShareTargetActivity, kind: Int) =
		selectOption(activity, kindFilter(activity), activity.getString(kind))

	private fun selectOption(activity: MatrixShareTargetActivity, spinner: Spinner, option: String) {
		val options = (0 until spinner.adapter.count).map { spinner.adapter.getItem(it).toString() }
		val position = options.indexOf(option)
		assertTrue("Expected option $option in $options", position >= 0)
		spinner.setSelection(position)
		shadowOf(activity.mainLooper).idle()
	}

	private fun confirmMessage(activity: MatrixShareTargetActivity): String {
		val dialog = activity.getActiveConfirmDialog()
		assertNotNull(dialog)
		val text = dialog!!.findViewById<TextView>(android.R.id.message)!!.text.toString()
		// The rooms here report no encryption state; MatrixSharePrivacyTest covers the others.
		val suffix = "\n\n" + activity.getString(R.string.matrix_share_encryption_unknown)
		assertTrue(text.endsWith(suffix))
		return text.removeSuffix(suffix)
	}

	private fun confirmText(activity: MatrixShareTargetActivity) =
		activity.getActiveConfirmDialog()!!.findViewById<EditText>(R.id.matrixShareText)!!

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

	private fun setUpButton(activity: MatrixShareTargetActivity) =
		activity.findViewById<Button>(R.id.matrixShareSetUp)

	@Test fun setUpIsOfferedOnlyForTheSignedOutResult() {
		val tasks = mutableListOf<Runnable>()
		connector.authorized = false
		val pending = show(executor = Executor { tasks.add(it) })
		assertEquals(View.GONE, setUpButton(pending).visibility)
		tasks.removeAt(0).run()
		shadowOf(pending.mainLooper).idle()
		assertEquals(View.VISIBLE, setUpButton(pending).visibility)

		connector.authorized = true
		assertEquals(View.GONE, setUpButton(show()).visibility)
		connector.threads = listOf(room("!a:example.org", "Room A"))
		assertEquals(View.GONE, setUpButton(show()).visibility)
		connector.failing = true
		assertEquals(View.GONE, setUpButton(show()).visibility)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun returningFromSetupReloadsRoomsOnceAndKeepsTheSharedText() {
		val app = application as LifecycleApplication
		Localizer.initialize(app.defaultSharedPreferences)
		connector.authorized = false
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val controller = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, share())
		val activity = controller.get()
		activity.setTheme(R.style.BriarTheme)
		controller.create().start().resume().visible()
		shadowOf(activity.mainLooper).idle()
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			assertTrue(activity.isFinishing)
			return
		}

		setUpButton(activity).performClick()
		setUpButton(activity).performClick()
		assertEquals(
			MatrixSetupActivity::class.java.name,
			shadowOf(app).nextStartedActivity.component!!.className,
		)
		assertNull(shadowOf(app).nextStartedActivity)

		connector.authorized = true
		connector.threads = listOf(room("!a:example.org", "Room A"))
		connector.threadLoads = 0
		controller.pause().stop().restart().start().resume()
		shadowOf(activity.mainLooper).idle()
		controller.pause().resume()
		shadowOf(activity.mainLooper).idle()
		assertEquals(1, connector.threadLoads)
		assertEquals(View.GONE, setUpButton(activity).visibility)

		shadowOf(rooms(activity)).performItemClick(0)
		assertEquals("https://example.org", confirmText(activity).text.toString())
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
		assertEquals(View.GONE, roomCount(activity).visibility)
		assertEquals(View.GONE, roomLimitNote(activity).visibility)
	}

	@Test fun emptyRoomListHidesRetry() {
		val activity = show()
		assertEquals(application.getString(R.string.matrix_share_no_rooms), status(activity))
		assertEquals(View.GONE, retry(activity).visibility)
		assertEquals(View.GONE, serverFilterLabel(activity).visibility)
		assertEquals(View.GONE, serverFilter(activity).visibility)
		assertEquals(View.GONE, roomCount(activity).visibility)
		assertEquals(View.GONE, roomLimitNote(activity).visibility)
	}

	@Test fun retryRecoversRoomsAndPreservesSharedDraftWithoutOverlappingLoads() {
		val tasks = mutableListOf<Runnable>()
		connector.failing = true
		val activity = show(executor = Executor { tasks.add(it) })
		assertEquals(application.getString(R.string.matrix_share_loading), status(activity))
		assertEquals(View.GONE, roomCount(activity).visibility)
		assertEquals(View.GONE, roomLimitNote(activity).visibility)
		tasks.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(application.getString(R.string.matrix_share_failed), status(activity))
		assertEquals(View.VISIBLE, retry(activity).visibility)
		assertEquals(View.GONE, roomCount(activity).visibility)
		assertEquals(View.GONE, roomLimitNote(activity).visibility)

		connector.failing = false
		connector.threads = listOf(room("!recovered:example.org", "Recovered"))
		retry(activity).performClick()
		assertEquals(application.getString(R.string.matrix_share_loading), status(activity))
		assertEquals(View.GONE, retry(activity).visibility)
		assertFalse(retry(activity).isEnabled)
		assertEquals(View.GONE, roomCount(activity).visibility)
		assertEquals(View.GONE, roomLimitNote(activity).visibility)
		retry(activity).performClick()
		assertEquals(1, tasks.size)
		tasks.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(application.getString(R.string.matrix_share_choose_room), status(activity))
		assertEquals(View.GONE, retry(activity).visibility)
		assertEquals(View.VISIBLE, roomCount(activity).visibility)
		assertEquals(
			activity.resources.getQuantityString(R.plurals.matrix_share_room_count, 1, 1, 1),
			roomCount(activity).text.toString(),
		)
		assertEquals(View.GONE, roomLimitNote(activity).visibility)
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
			activity.getString(R.string.matrix_share_confirm_message, "Room B (!b:example.org)"),
			confirmMessage(activity),
		)
		assertEquals("https://example.org", confirmText(activity).text.toString())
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

	@Test fun editedTextBecomesTheDraftAndTheShareIntentIsUnchanged() {
		connector.threads = listOf(room("!a:example.org", "Room A"))
		val shared = "https://example.org\nSent from Example App"
		val intent = share(shared)
		val activity = show(intent)
		shadowOf(rooms(activity)).performItemClick(0)
		val editor = confirmText(activity)
		assertEquals(shared, editor.text.toString())
		editor.text.delete("https://example.org".length, editor.text.length)
		confirmSelectedRoom(activity)

		assertEquals(
			"https://example.org",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"),
		)
		assertEquals(shared, intent.getStringExtra(Intent.EXTRA_TEXT))
		assertEquals(shared, activity.intent.getStringExtra(Intent.EXTRA_TEXT))
	}

	@Test fun blankTextCannotBeSubmittedAndCancelDiscardsTheEdit() {
		connector.threads = listOf(room("!a:example.org", "Room A"))
		val activity = show()
		shadowOf(rooms(activity)).performItemClick(0)
		val dialog = activity.getActiveConfirmDialog()!!
		val confirm = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
		val editor = confirmText(activity)

		editor.setText(" \n\t")
		assertFalse(confirm.isEnabled)
		assertEquals(activity.getString(R.string.matrix_share_text_blank), editor.error.toString())

		editor.setText("edited")
		assertTrue(confirm.isEnabled)
		assertNull(editor.error)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"))
		dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		shadowOf(activity.mainLooper).idle()
		shadowOf(rooms(activity)).performItemClick(0)
		assertEquals("https://example.org", confirmText(activity).text.toString())
	}

	@Test fun editedTextSurvivesRepeatedRecreationAndBecomesTheDraft() {
		connector.threads = listOf(room("!a:example.org", "Room A"))
		val initial = show()
		shadowOf(rooms(initial)).performItemClick(0)
		confirmText(initial).setText("edited")

		connector.failing = true
		val failed = show(savedInstanceState = saveSelection(initial))
		connector.failing = false
		val rotated = show(savedInstanceState = saveSelection(failed))
		assertEquals("edited", confirmText(rotated).text.toString())
		confirmSelectedRoom(rotated)

		assertEquals(
			"edited",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"),
		)
		assertTrue(saveSelection(rotated).isEmpty)
	}

	@Test fun cancelAfterRecreationDropsTheEditAndRestoredBlankTextStaysRejected() {
		connector.threads = listOf(room("!a:example.org", "Room A"))
		val initial = show()
		shadowOf(rooms(initial)).performItemClick(0)
		confirmText(initial).setText(" ")

		val rotated = show(savedInstanceState = saveSelection(initial))
		val dialog = rotated.getActiveConfirmDialog()!!
		assertEquals(" ", confirmText(rotated).text.toString())
		assertFalse(dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled)
		dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		shadowOf(rotated.mainLooper).idle()
		assertTrue(saveSelection(rotated).isEmpty)
		shadowOf(rooms(rotated)).performItemClick(0)
		assertEquals("https://example.org", confirmText(rotated).text.toString())
	}

	private fun titledShare(subject: String?, text: String = "https://example.org/page") =
		share(text).putExtra(Intent.EXTRA_SUBJECT, subject)

	@Test fun pageTitleIsPrefilledAboveALoneLinkOnly() {
		val link = "https://example.org/page"
		fun shared(subject: String?, text: String = link) =
			MatrixShareTargetActivity.sharedText(titledShare(subject, text))

		assertEquals("Synthetic page\n$link", shared(" Synthetic page ", " $link\n"))
		val longest = "a".repeat(MatrixShareTargetActivity.MAX_TITLE_LENGTH)
		assertEquals("$longest\n$link", shared(longest))
		val ignored = listOf(
			null,
			" ",
			"\u200B",
			link,
			link.uppercase(),
			"Page $link",
			longest + "a",
		) + "\n\u000B\u000C\r\u0085\u2028\u2029".map { "Two${it}lines" }
		ignored.forEach { assertEquals(link, shared(it)) }
		listOf("plain words", "See $link", "$link $link", "$link\n$link", "https://").forEach {
			assertEquals(it, shared("Synthetic page", it))
		}
	}

	@Test fun titledLinkIsEditableSurvivesRotationAndBecomesTheDraft() {
		connector.threads = listOf(room("!a:example.org", "Room"))
		val intent = titledShare("Synthetic page")
		val prefilled = "Synthetic page\nhttps://example.org/page"
		val first = show(intent)
		shadowOf(rooms(first)).performItemClick(0)
		assertEquals(prefilled, confirmText(first).text.toString())

		val untouched = show(intent, savedInstanceState = saveSelection(first))
		assertEquals(prefilled, confirmText(untouched).text.toString())
		confirmText(untouched).setText("$prefilled edited")

		val restored = show(intent, savedInstanceState = saveSelection(untouched))
		assertEquals("$prefilled edited", confirmText(restored).text.toString())
		confirmSelectedRoom(restored)
		assertEquals(
			"$prefilled edited",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"),
		)
	}

	private fun rowTexts(activity: MatrixShareTargetActivity) =
		(0 until rooms(activity).count).map { rooms(activity).getItemAtPosition(it) }

	@Test fun textShareMarksDraftRoomsWithoutChangingTheNameFilter() {
		connector.threads = listOf(
			room("!a:example.org", "Room A", direct = true),
			room("!b:example.org", "Room B"),
		)
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!a:example.org", "Secret words")
		val activity = show()
		val direct = activity.getString(R.string.matrix_share_row_direct, "Room A")
		val marked = activity.getString(R.string.matrix_share_row_draft, direct)
		assertEquals(listOf(marked, "Room B"), rowTexts(activity))

		val filter = activity.findViewById<EditText>(R.id.matrixShareFilter)
		filter.setText("Room A")
		assertEquals(listOf(marked), rowTexts(activity))
		filter.setText("Draft")
		assertEquals(emptyList<Any>(), rowTexts(activity))
	}

	@Test fun streamShareLeavesDraftRoomsUnmarked() {
		connector.threads = listOf(room("!a:example.org", "Room A"))
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!a:example.org", "See this:")
		val stream = Intent(Intent.ACTION_SEND)
			.setType("image/png")
			.putExtra(Intent.EXTRA_STREAM, Uri.parse("content://synthetic.images/1"))
		assertEquals(listOf("Room A"), rowTexts(show(stream)))
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun returningToThePickerRefreshesDraftMarkers() {
		val app = application as LifecycleApplication
		Localizer.initialize(app.defaultSharedPreferences)
		connector.threads = listOf(room("!a:example.org", "Room A"))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val controller = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, share())
		val activity = controller.get()
		activity.setTheme(R.style.BriarTheme)
		controller.create().start().resume().visible()
		shadowOf(activity.mainLooper).idle()
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			assertTrue(activity.isFinishing)
			return
		}
		assertEquals(listOf("Room A"), rowTexts(activity))

		controller.pause().stop()
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!a:example.org", "See this:")
		controller.restart().start().resume()
		val marked = activity.getString(R.string.matrix_share_row_draft, "Room A")
		assertEquals(listOf(marked), rowTexts(activity))

		controller.pause()
		ConnectorDraftStore.clearDraft(ConnectorSources.MATRIX_ID, "!a:example.org")
		controller.resume()
		assertEquals(listOf("Room A"), rowTexts(activity))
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

	@Test fun confirmationWarnsOnlyForTheRoomWithAnUnsentDraftAlsoAfterRotation() {
		connector.threads = listOf(
			room("!a:example.org", "Room A"),
			room("!b:example.org", "Room B"),
		)
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!a:example.org", "See this:")
		val activity = show()
		val warning = activity.getString(
			R.string.matrix_share_existing_draft_confirm_message,
			"Room A (!a:example.org)",
		)
		shadowOf(rooms(activity)).performItemClick(1)
		assertEquals(
			activity.getString(R.string.matrix_share_confirm_message, "Room B (!b:example.org)"),
			confirmMessage(activity),
		)
		shadowOf(rooms(activity)).performItemClick(0)
		assertEquals(warning, confirmMessage(activity))

		val rotated = show(savedInstanceState = saveSelection(activity))
		assertEquals(warning, confirmMessage(rotated))
		assertEquals("https://example.org", confirmText(rotated).text.toString())
	}

	@Test fun cancelAndReselectDuplicateLabelConfirmsFullIdAndUnchangedBodyOnce() {
		connector.threads = listOf(
			room("!first:example.org", "General"),
			room("!second:example.org", "General"),
		)
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!first:example.org", "Keep")
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!second:example.org", "Existing")
		val body = "<b>" + "x".repeat(156) + "🌊hidden tail"
		val activity = show(share(body))
		val list = rooms(activity)

		shadowOf(list).performItemClick(0)
		val firstDialog = activity.getActiveConfirmDialog()!!
		assertEquals(
			activity.getString(
				R.string.matrix_share_existing_draft_confirm_message,
				"General (!first:example.org)",
			),
			confirmMessage(activity),
		)
		assertEquals(body, confirmText(activity).text.toString())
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
			activity.getString(
				R.string.matrix_share_existing_draft_confirm_message,
				"General (!second:example.org)",
			),
			confirmMessage(activity),
		)
		assertEquals(body, confirmText(activity).text.toString())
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
			activity.getString(
				R.string.matrix_share_existing_draft_confirm_message,
				"!invisible:example.org",
			),
			confirmMessage(activity),
		)
		assertEquals("https://example.org", confirmText(activity).text.toString())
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

	@Test fun rotationRestoresSelectedRoomByIdAfterFreshReorderedResultsAndRequiresConfirmation() {
		connector.threads = listOf(
			room("!a:example.org", "Room A"),
			room("!b:example.org", "General"),
			room("!c:example.org", "General"),
		)
		val secretPayload = "https://example.org/private-share-payload"
		val initial = show(share(secretPayload))
		shadowOf(rooms(initial)).performItemClick(1)
		assertNotNull(initial.getActiveConfirmDialog())

		val saved = saveSelection(initial)
		assertEquals(setOf(MatrixShareTargetActivity.STATE_SELECTED_ROOM_ID), saved.keySet())
		assertEquals(
			"!b:example.org",
			saved.getString(MatrixShareTargetActivity.STATE_SELECTED_ROOM_ID),
		)

		val tasks = mutableListOf<Runnable>()
		val rotated = show(
			intent = share(secretPayload),
			executor = Executor { tasks.add(it) },
			savedInstanceState = saved,
		)
		assertEquals(application.getString(R.string.matrix_share_loading), status(rotated))
		assertNull(rotated.getActiveConfirmDialog())
		assertNull(shadowOf(application).nextStartedActivity)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!b:example.org"))

		connector.threads = listOf(
			room("!c:example.org", "General"),
			room("!a:example.org", "Room A"),
			room("!b:example.org", "Renamed"),
		)
		tasks.removeAt(0).run()
		shadowOf(rotated.mainLooper).idle()

		assertEquals(2, rooms(rotated).checkedItemPosition)
		assertNull(shadowOf(application).nextStartedActivity)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!b:example.org"))
		assertFalse(rotated.isFinishing)
		assertEquals(
			rotated.getString(R.string.matrix_share_confirm_message, "Renamed (!b:example.org)"),
			confirmMessage(rotated),
		)
		assertEquals(secretPayload, confirmText(rotated).text.toString())

		confirmSelectedRoom(rotated)
		val started = shadowOf(application).nextStartedActivity
		assertEquals("!b:example.org", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
		assertEquals("Renamed", started.getStringExtra(ConnectorConversationActivity.THREAD_TITLE))
		assertEquals(
			secretPayload,
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!b:example.org"),
		)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"))
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!c:example.org"))
		assertTrue(rotated.isFinishing)
	}

	@Test fun rotationClearsSelectionWhenSelectedRoomIsRemovedOrBecomesInvite() {
		connector.threads = listOf(
			room("!a:example.org", "Room A"),
			room("!b:example.org", "Room B"),
		)
		val initial = show()
		shadowOf(rooms(initial)).performItemClick(1)
		val saved = saveSelection(initial)

		connector.threads = listOf(
			room("!a:example.org", "Room A"),
			room("!c:example.org", "Room C"),
		)
		val rotatedRemoved = show(savedInstanceState = saved)
		assertNull(rotatedRemoved.getActiveConfirmDialog())
		assertEquals(ListView.INVALID_POSITION, rooms(rotatedRemoved).checkedItemPosition)
		assertEquals(
			application.getString(R.string.matrix_share_selected_room_unavailable),
			status(rotatedRemoved),
		)
		assertNull(shadowOf(application).nextStartedActivity)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!b:example.org"))
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!c:example.org"))
		assertTrue(saveSelection(rotatedRemoved).isEmpty)

		connector.threads = listOf(
			room("!a:example.org", "Room A"),
			room("!b:example.org", "Room B", invited = true),
		)
		val rotatedInvited = show(savedInstanceState = saved)
		assertNull(rotatedInvited.getActiveConfirmDialog())
		assertEquals(ListView.INVALID_POSITION, rooms(rotatedInvited).checkedItemPosition)
		assertEquals(
			application.getString(R.string.matrix_share_selected_room_unavailable),
			status(rotatedInvited),
		)
		assertNull(shadowOf(application).nextStartedActivity)
		assertTrue(saveSelection(rotatedInvited).isEmpty)

		shadowOf(rooms(rotatedInvited)).performItemClick(0)
		confirmSelectedRoom(rotatedInvited)
		val started = shadowOf(application).nextStartedActivity
		assertEquals("!a:example.org", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
	}

	@Test fun rotationAfterCancelClearsStateAndLoadFailureWaitsForRetry() {
		connector.threads = listOf(
			room("!a:example.org", "Room A"),
			room("!b:example.org", "Room B"),
		)
		val initial = show()
		shadowOf(rooms(initial)).performItemClick(0)
		initial.getActiveConfirmDialog()!!.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		shadowOf(initial.mainLooper).idle()
		assertEquals(ListView.INVALID_POSITION, rooms(initial).checkedItemPosition)
		assertTrue(saveSelection(initial).isEmpty)

		shadowOf(rooms(initial)).performItemClick(1)
		val saved = saveSelection(initial)

		connector.failing = true
		val failed = show(savedInstanceState = saved)
		assertEquals(application.getString(R.string.matrix_share_failed), status(failed))
		assertNull(failed.getActiveConfirmDialog())
		assertEquals(
			"!b:example.org",
			saveSelection(failed).getString(MatrixShareTargetActivity.STATE_SELECTED_ROOM_ID),
		)

		connector.failing = false
		connector.threads = listOf(
			room("!b:example.org", "Room B"),
			room("!a:example.org", "Room A"),
		)
		retry(failed).performClick()
		shadowOf(failed.mainLooper).idle()
		assertEquals(0, rooms(failed).checkedItemPosition)
		assertNotNull(failed.getActiveConfirmDialog())
		assertNull(shadowOf(application).nextStartedActivity)
		assertEquals(
			failed.getString(R.string.matrix_share_confirm_message, "Room B (!b:example.org)"),
			confirmMessage(failed),
		)
		assertEquals("https://example.org", confirmText(failed).text.toString())
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun lifecycleRecreateRestoresSelectionByIdOnlyAfterFreshLoad() {
		val app = application as LifecycleApplication
		Localizer.initialize(app.defaultSharedPreferences)
		connector.threads = listOf(
			room("!a:example.org", "Room A"),
			room("!b:example.org", "Room B"),
		)
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val controller = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, share())
		controller.get().setTheme(R.style.BriarTheme)
		controller.create().start().resume().visible()
		shadowOf(controller.get().mainLooper).idle()
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			assertTrue(controller.get().isFinishing)
			return
		}
		shadowOf(rooms(controller.get())).performItemClick(1)
		assertNotNull(controller.get().getActiveConfirmDialog())

		connector.threads = listOf(
			room("!b:example.org", "Room B"),
			room("!a:example.org", "Room A"),
		)
		controller.recreate()
		shadowOf(controller.get().mainLooper).idle()
		val recreated = controller.get()
		assertEquals(0, rooms(recreated).checkedItemPosition)
		assertNull(shadowOf(app).nextStartedActivity)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!b:example.org"))
		assertEquals(
			recreated.getString(R.string.matrix_share_confirm_message, "Room B (!b:example.org)"),
			confirmMessage(recreated),
		)
		assertEquals("https://example.org", confirmText(recreated).text.toString())
		confirmSelectedRoom(recreated)
		val started = shadowOf(app).nextStartedActivity
		assertEquals("!b:example.org", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
		assertEquals(
			"https://example.org",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!b:example.org"),
		)
	}

	@Test fun serverFilterSeparatesIdenticalLabelsAcrossServersAndClearsToRestoreAll() {
		connector.threads = listOf(
			room("!a:alpha.example", "General"),
			room("!b:beta.example", "General"),
			room("!c:Alpha.Example", "Notes"),
			room("!d:alpha.example:8448", "Staging"),
			room("!v12opaque", "Local"),
			room("!inv:gamma.example", "Invited", invited = true),
		)
		val activity = show()
		val list = rooms(activity)
		val filter = activity.findViewById<EditText>(R.id.matrixShareFilter)
		val clear = activity.findViewById<Button>(R.id.matrixShareClear)
		val spinner = serverFilter(activity)
		val spinnerLabel = serverFilterLabel(activity)
		fun labels() = (0 until list.count).map { list.getItemAtPosition(it) }

		assertEquals(View.VISIBLE, spinnerLabel.visibility)
		assertEquals(R.id.matrixShareServerFilter, spinnerLabel.labelFor)
		assertEquals(
			activity.getString(R.string.matrix_share_server_filter),
			spinnerLabel.text.toString(),
		)
		assertEquals(View.VISIBLE, spinner.visibility)
		assertNull(spinner.contentDescription)
		assertEquals(
			listOf(
				activity.getString(R.string.matrix_share_all_servers),
				"alpha.example",
				"alpha.example:8448",
				"beta.example",
			),
			(0 until spinner.adapter.count).map { spinner.adapter.getItem(it) },
		)
		val original = labels()
		assertEquals(1, connector.threadLoads)
		assertFalse(clear.isEnabled)

		connector.threads = emptyList()
		selectServer(activity, "beta.example")
		assertEquals(listOf("General (!b:beta.example)"), labels())
		assertTrue(clear.isEnabled)
		assertEquals(activity.getString(R.string.matrix_share_choose_room), status(activity))

		selectServer(activity, "alpha.example")
		assertEquals(listOf("General (!a:alpha.example)", "Notes"), labels())
		filter.setText("gen")
		assertEquals(listOf("General (!a:alpha.example)"), labels())
		filter.setText("missing")
		assertEquals(0, list.count)
		assertEquals(activity.getString(R.string.matrix_share_no_matches), status(activity))

		clear.performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals("", filter.text.toString())
		assertEquals(0, spinner.selectedItemPosition)
		assertFalse(clear.isEnabled)
		assertEquals(original, labels())
		assertEquals(activity.getString(R.string.matrix_share_choose_room), status(activity))
		assertEquals(1, connector.threadLoads)

		selectServer(activity, "beta.example")
		shadowOf(list).performItemClick(0)
		assertEquals(
			activity.getString(R.string.matrix_share_confirm_message, "General (!b:beta.example)"),
			confirmMessage(activity),
		)
		assertEquals("https://example.org", confirmText(activity).text.toString())
		confirmSelectedRoom(activity)
		val started = shadowOf(application).nextStartedActivity
		assertEquals("!b:beta.example", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
		assertEquals(
			"https://example.org",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!b:beta.example"),
		)
		assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:alpha.example"))
	}

	@Test fun singleServerHidesFilterAndAllServersKeepsTextQuery() {
		connector.threads = listOf(
			room("!a:example.org", "General"),
			room("!b:example.org", "News"),
		)
		val single = show()
		assertEquals(View.GONE, serverFilterLabel(single).visibility)
		assertEquals(View.GONE, serverFilter(single).visibility)

		connector.threads = listOf(
			room("!a:alpha.example", "General"),
			room("!b:beta.example", "General"),
			room("!c:beta.example", "News"),
		)
		val multi = show()
		val list = rooms(multi)
		val filter = multi.findViewById<EditText>(R.id.matrixShareFilter)
		val clear = multi.findViewById<Button>(R.id.matrixShareClear)
		fun labels() = (0 until list.count).map { list.getItemAtPosition(it) }

		filter.setText("General")
		selectServer(multi, "beta.example")
		assertEquals(listOf("General (!b:beta.example)"), labels())

		selectServer(multi, multi.getString(R.string.matrix_share_all_servers))
		assertEquals(listOf("General (!a:alpha.example)", "General (!b:beta.example)"), labels())
		assertTrue(clear.isEnabled)
	}

	@Test fun rotationWithMultipleServersPreservesRestoredSelection() {
		connector.threads = listOf(
			room("!a:alpha.example", "General"),
			room("!b:beta.example", "General"),
		)
		val initial = show()
		shadowOf(rooms(initial)).performItemClick(1)
		val saved = saveSelection(initial)

		connector.threads = listOf(
			room("!b:beta.example", "General"),
			room("!a:alpha.example", "General"),
		)
		val rotated = show(savedInstanceState = saved)
		assertEquals(View.VISIBLE, serverFilter(rotated).visibility)
		assertEquals(0, serverFilter(rotated).selectedItemPosition)
		assertEquals(0, rooms(rotated).checkedItemPosition)
		assertEquals(
			rotated.getString(R.string.matrix_share_confirm_message, "General (!b:beta.example)"),
			confirmMessage(rotated),
		)
		assertEquals("https://example.org", confirmText(rotated).text.toString())
	}

	@Test fun rowsMarkKnownRoomKindsWithoutChangingFilteringOrSelection() {
		connector.threads = listOf(
			room("!a:example.org", "General", direct = true),
			room("!b:example.org", "General", direct = false),
			room("!c:example.org", "Unsorted"),
		)
		val activity = show()
		val filter = activity.findViewById<EditText>(R.id.matrixShareFilter)
		val direct = "General (!a:example.org) · Direct"
		val group = "General (!b:example.org) · Group"
		assertEquals(listOf(direct, group, "Unsorted"), labels(activity))

		for (suffix in listOf("Direct", "Group", "·")) {
			filter.setText(suffix)
			assertEquals(suffix, 0, rooms(activity).count)
		}
		filter.setText("general (!b:example.org)")
		assertEquals(listOf(group), labels(activity))
		filter.setText("!a:")
		assertEquals(listOf(direct), labels(activity))
		filter.setText("!b:")
		shadowOf(rooms(activity)).performItemClick(0)
		assertEquals(
			activity.getString(R.string.matrix_share_confirm_message, "General (!b:example.org)"),
			confirmMessage(activity),
		)
		confirmSelectedRoom(activity)
		val started = shadowOf(application).nextStartedActivity
		assertEquals("!b:example.org", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
		assertEquals("General", started.getStringExtra(ConnectorConversationActivity.THREAD_TITLE))
	}

	private val filterRooms
		get() = listOf(
			room("!a:alpha.example", "Ada", direct = true),
			room("!b:beta.example", "Bob", direct = true),
			room("!c:beta.example", "Club", direct = false),
		)

	private fun labels(activity: MatrixShareTargetActivity) =
		(0 until rooms(activity).count).map { rooms(activity).getItemAtPosition(it) }

	/** A screen narrowed to direct chats on beta.example, and the state it saves. */
	private fun narrowedState(): Bundle {
		connector.threads = filterRooms
		val activity = show()
		selectServer(activity, "beta.example")
		selectKind(activity, R.string.matrix_share_direct_chats)
		return saveSelection(activity)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun lifecycleRecreateKeepsServerAndKindFilters() {
		val app = application as LifecycleApplication
		Localizer.initialize(app.defaultSharedPreferences)
		connector.threads = filterRooms
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val controller = Robolectric.buildActivity(MatrixShareTargetActivity::class.java, share())
		controller.get().setTheme(R.style.BriarTheme)
		controller.create().start().resume().visible()
		shadowOf(controller.get().mainLooper).idle()
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			assertTrue(controller.get().isFinishing)
			return
		}
		selectServer(controller.get(), "beta.example")
		selectKind(controller.get(), R.string.matrix_share_direct_chats)

		// A new server sorts first, so the saved choice moves to another position.
		connector.threads = filterRooms + room("!d:aaa.example", "Dee", direct = true)
		controller.recreate()
		shadowOf(controller.get().mainLooper).idle()
		val recreated = controller.get()
		assertEquals("beta.example", serverFilter(recreated).selectedItem)
		assertEquals(1, kindFilter(recreated).selectedItemPosition)
		assertEquals(listOf("Bob · Direct"), labels(recreated))
		assertTrue(recreated.findViewById<Button>(R.id.matrixShareClear).isEnabled)
	}

	@Test fun filtersSurviveRepeatedRecreationAndAFailedLoad() {
		val saved = narrowedState()
		connector.failing = true
		val failed = show(savedInstanceState = saved)
		val savedAgain = saveSelection(failed)
		connector.failing = false
		retry(failed).performClick()
		shadowOf(failed.mainLooper).idle()

		for (activity in listOf(failed, show(savedInstanceState = savedAgain))) {
			assertEquals(2, serverFilter(activity).selectedItemPosition)
			assertEquals(1, kindFilter(activity).selectedItemPosition)
			assertEquals(listOf("Bob · Direct"), labels(activity))
		}
	}

	@Test fun vanishedServerAndSingleServerReloadDropTheSavedServer() {
		val saved = narrowedState()
		val reloads = listOf(
			filterRooms.filterNot { it.threadId.endsWith("beta.example") } +
				room("!g:gamma.example", "Gus", direct = false),
			filterRooms.filter { it.threadId.endsWith("beta.example") },
		)
		for (threads in reloads) {
			connector.threads = threads
			val activity = show(savedInstanceState = saved)
			assertTrue(serverFilter(activity).selectedItemPosition <= 0)
			assertEquals(1, kindFilter(activity).selectedItemPosition)
			assertFalse(
				saveSelection(activity)
					.containsKey(MatrixShareTargetActivity.STATE_SELECTED_SERVER),
			)
		}
	}

	@Test fun vanishedRoomKindDropsTheSavedKind() {
		val saved = narrowedState()
		connector.threads = filterRooms.filter { it.isDirect == true }
		val activity = show(savedInstanceState = saved)
		assertEquals(View.GONE, kindFilter(activity).visibility)
		assertEquals(listOf("Bob · Direct"), labels(activity))
		assertFalse(
			saveSelection(activity).containsKey(MatrixShareTargetActivity.STATE_SELECTED_DIRECT),
		)
	}

	@Test fun clearBeforeRecreationResetsBothFilters() {
		val narrowed = show(savedInstanceState = narrowedState())
		narrowed.findViewById<Button>(R.id.matrixShareClear).performClick()
		shadowOf(narrowed.mainLooper).idle()
		val saved = saveSelection(narrowed)
		assertTrue(saved.isEmpty)

		val activity = show(savedInstanceState = saved)
		assertEquals(0, serverFilter(activity).selectedItemPosition)
		assertEquals(0, kindFilter(activity).selectedItemPosition)
		assertEquals(listOf("Ada · Direct", "Bob · Direct", "Club · Group"), labels(activity))
	}

	@Test fun roomCountUpdatesLiveAcrossTextAndServerFiltersAndClear() {
		connector.threads = listOf(
			room("!a:alpha.example", "General"),
			room("!b:beta.example", "General"),
			room("!c:beta.example", "News"),
		)
		val activity = show()
		val filter = activity.findViewById<EditText>(R.id.matrixShareFilter)
		val clear = activity.findViewById<Button>(R.id.matrixShareClear)
		val count = roomCount(activity)
		val limitNote = roomLimitNote(activity)
		fun expectedCount(visible: Int) =
			activity.resources.getQuantityString(R.plurals.matrix_share_room_count, 3, visible, 3)

		assertEquals(View.VISIBLE, count.visibility)
		assertEquals(expectedCount(3), count.text.toString())
		assertEquals(View.GONE, limitNote.visibility)
		assertEquals(1, connector.threadLoads)

		selectServer(activity, "alpha.example")
		assertEquals(expectedCount(1), count.text.toString())
		assertEquals(View.GONE, limitNote.visibility)

		filter.setText("missing")
		assertEquals(expectedCount(0), count.text.toString())
		assertEquals(activity.getString(R.string.matrix_share_no_matches), status(activity))
		assertEquals(View.GONE, limitNote.visibility)

		clear.performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals(expectedCount(3), count.text.toString())
		assertEquals(activity.getString(R.string.matrix_share_choose_room), status(activity))

		filter.setText("News")
		assertEquals(expectedCount(1), count.text.toString())

		selectServer(activity, "alpha.example")
		assertEquals(expectedCount(0), count.text.toString())

		clear.performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals(expectedCount(3), count.text.toString())
		assertEquals(1, connector.threadLoads)
	}

	@Test fun boundNoteAppearsOnlyWhenLoadedRoomsReachRoomLimit() {
		val limit = MatrixShareTargetActivity.ROOM_LIMIT
		val belowLimitJoined = limit - 2
		connector.threads = (1..belowLimitJoined).map { index ->
			room("!room$index:example.org", "Room $index")
		} + room("!invite:example.org", "Invited", invited = true)
		val under = show()
		assertEquals(View.VISIBLE, roomCount(under).visibility)
		assertEquals(
			under.resources.getQuantityString(
				R.plurals.matrix_share_room_count,
				belowLimitJoined,
				belowLimitJoined,
				belowLimitJoined,
			),
			roomCount(under).text.toString(),
		)
		assertEquals(View.GONE, roomLimitNote(under).visibility)

		val atLimitJoined = limit - 1
		connector.threadLoads = 0
		connector.threads = (1..atLimitJoined).map { index ->
			room("!room$index:example.org", "Room $index")
		} + room("!invite:example.org", "Invited", invited = true)
		val atLimitWithInvite = show()
		assertEquals(View.VISIBLE, roomCount(atLimitWithInvite).visibility)
		assertEquals(
			atLimitWithInvite.resources.getQuantityString(
				R.plurals.matrix_share_room_count,
				atLimitJoined,
				atLimitJoined,
				atLimitJoined,
			),
			roomCount(atLimitWithInvite).text.toString(),
		)
		assertEquals(View.VISIBLE, roomLimitNote(atLimitWithInvite).visibility)
		assertEquals(
			atLimitWithInvite.getString(R.string.matrix_share_room_limit_note, limit),
			roomLimitNote(atLimitWithInvite).text.toString(),
		)

		connector.threadLoads = 0
		connector.threads = (1..limit).map { index ->
			val server = if (index == 1) "alpha.example" else "beta.example"
			room("!room$index:$server", "Room $index")
		}
		val atLimit = show()
		val filter = atLimit.findViewById<EditText>(R.id.matrixShareFilter)
		val clear = atLimit.findViewById<Button>(R.id.matrixShareClear)
		val expectedNote = atLimit.getString(R.string.matrix_share_room_limit_note, limit)
		fun expectedCount(visible: Int) =
			atLimit.resources.getQuantityString(R.plurals.matrix_share_room_count, limit, visible, limit)

		assertEquals(View.VISIBLE, roomCount(atLimit).visibility)
		assertEquals(expectedCount(limit), roomCount(atLimit).text.toString())
		assertEquals(View.VISIBLE, roomLimitNote(atLimit).visibility)
		assertEquals(expectedNote, roomLimitNote(atLimit).text.toString())

		selectServer(atLimit, "alpha.example")
		assertEquals(expectedCount(1), roomCount(atLimit).text.toString())
		assertEquals(View.VISIBLE, roomLimitNote(atLimit).visibility)

		filter.setText("missing")
		assertEquals(expectedCount(0), roomCount(atLimit).text.toString())
		assertEquals(View.VISIBLE, roomLimitNote(atLimit).visibility)

		clear.performClick()
		shadowOf(atLimit.mainLooper).idle()
		assertEquals(expectedCount(limit), roomCount(atLimit).text.toString())
		assertEquals(View.VISIBLE, roomLimitNote(atLimit).visibility)
		assertEquals(1, connector.threadLoads)
	}

	@Test fun roomKindFilterCombinesWithTextAndServerAndClearResetsIt() {
		connector.threads = listOf(
			room("!a:alpha.example", "Ada", direct = true),
			room("!b:beta.example", "Bob", direct = true),
			room("!c:alpha.example", "Club", direct = false),
			room("!d:alpha.example", "Unsorted"),
		)
		val activity = show()
		val list = rooms(activity)
		val filter = activity.findViewById<EditText>(R.id.matrixShareFilter)
		val clear = activity.findViewById<Button>(R.id.matrixShareClear)
		val spinner = kindFilter(activity)
		val label = activity.findViewById<TextView>(R.id.matrixShareKindFilterLabel)
		fun labels() = (0 until list.count).map { list.getItemAtPosition(it) }

		assertEquals(View.VISIBLE, spinner.visibility)
		assertEquals(View.VISIBLE, label.visibility)
		assertEquals(R.id.matrixShareKindFilter, label.labelFor)
		assertEquals(listOf("Ada · Direct", "Bob · Direct", "Club · Group", "Unsorted"), labels())
		assertFalse(clear.isEnabled)

		selectKind(activity, R.string.matrix_share_group_rooms)
		assertEquals(listOf("Club · Group"), labels())
		assertTrue(clear.isEnabled)
		selectKind(activity, R.string.matrix_share_direct_chats)
		assertEquals(listOf("Ada · Direct", "Bob · Direct"), labels())
		selectServer(activity, "alpha.example")
		assertEquals(listOf("Ada · Direct"), labels())
		filter.setText("bob")
		assertEquals(0, list.count)
		assertEquals(activity.getString(R.string.matrix_share_no_matches), status(activity))

		clear.performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals(0, spinner.selectedItemPosition)
		assertEquals(0, serverFilter(activity).selectedItemPosition)
		assertEquals("", filter.text.toString())
		assertEquals(listOf("Ada · Direct", "Bob · Direct", "Club · Group", "Unsorted"), labels())
		assertFalse(clear.isEnabled)

		selectKind(activity, R.string.matrix_share_direct_chats)
		clear.performClick()
		shadowOf(activity.mainLooper).idle()
		assertEquals(0, spinner.selectedItemPosition)
		assertEquals(4, list.count)
		assertEquals(1, connector.threadLoads)

		selectKind(activity, R.string.matrix_share_group_rooms)
		shadowOf(list).performItemClick(0)
		confirmSelectedRoom(activity)
		val started = shadowOf(application).nextStartedActivity
		assertEquals("!c:alpha.example", started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
	}

	@Test fun roomKindFilterIsHiddenUnlessBothDirectAndGroupRoomsAreLoaded() {
		val singleKindLists = listOf(
			listOf(true, true),
			listOf(false, false),
			listOf(true, null),
			listOf(false, null),
			listOf(null, null),
		)
		for (kinds in singleKindLists) {
			connector.threads = kinds.mapIndexed { index, direct ->
				room("!$index:example.org", "Room $index", direct = direct)
			}
			val activity = show()
			val label = activity.findViewById<TextView>(R.id.matrixShareKindFilterLabel)
			assertEquals("$kinds", View.GONE, kindFilter(activity).visibility)
			assertEquals("$kinds", View.GONE, label.visibility)
			assertEquals(2, rooms(activity).count)
		}
	}

	private fun imageShare(uri: Uri) =
		Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)

	private fun imageUri(open: () -> InputStream = { byteArrayOf(1, 2, 3).inputStream() }): Uri =
		ImageProvider(open, application).also { it.register() }.uri

	/** Streams [size] zero bytes without allocating a matching backing array on the test heap. */
	private fun zeroStream(size: Int): InputStream = object : InputStream() {
		private var remaining = size
		override fun read(): Int = if (remaining <= 0) -1 else 0.also { remaining-- }
		override fun read(b: ByteArray, off: Int, len: Int): Int {
			if (len == 0) return 0
			if (remaining <= 0) return -1
			val count = minOf(len, remaining)
			b.fill(0, off, off + count)
			remaining -= count
			return count
		}
	}

	/** Runs the real lifecycle, which the send result is delivered through. */
	private fun launchImage(
		uri: Uri,
		executor: Executor = Executor { it.run() },
		intent: Intent = imageShare(uri),
	): ActivityController<MatrixShareTargetActivity> {
		val app = application as LifecycleApplication
		Localizer.initialize(app.defaultSharedPreferences)
		connector.threads = listOf(room("!a:example.org", "Room A"))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(executor)
		val controller =
			Robolectric.buildActivity(MatrixShareTargetActivity::class.java, intent)
		controller.get().setTheme(R.style.BriarTheme)
		controller.create().start().resume().visible()
		shadowOf(controller.get().mainLooper).idle()
		return controller
	}

	private fun chooseRoomAndSend(activity: MatrixShareTargetActivity) {
		shadowOf(rooms(activity)).performItemClick(0)
		confirmSelectedRoom(activity)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun imageIsSentOnceOnlyAfterConfirmationThenTheRoomOpens() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		ConnectorDraftStore.setDraft(ConnectorSources.MATRIX_ID, "!a:example.org", "See this:")
		val activity = launchImage(imageUri()).get()
		shadowOf(rooms(activity)).performItemClick(0)
		assertEquals(
			activity.getString(
				R.string.matrix_share_image_confirm_message,
				"Room A (!a:example.org)",
			),
			confirmMessage(activity),
		)
		assertNull(activity.getActiveConfirmDialog()!!.findViewById<EditText>(R.id.matrixShareText))
		assertTrue(connector.sentImages.isEmpty())

		val confirm =
			activity.getActiveConfirmDialog()!!.getButton(DialogInterface.BUTTON_POSITIVE)
		confirm.performClick()
		confirm.performClick()
		shadowOf(activity.mainLooper).idle()

		val sent = connector.sentImages.single()
		assertEquals("!a:example.org", sent.threadId)
		assertEquals(listOf<Byte>(1, 2, 3), sent.bytes)
		assertEquals("image/png", sent.mimeType)
		val app = application as LifecycleApplication
		assertEquals(
			"!a:example.org",
			shadowOf(app).nextStartedActivity
				.getStringExtra(ConnectorConversationActivity.THREAD_ID),
		)
		assertEquals(
			"See this:",
			ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"),
		)
		assertTrue(activity.isFinishing)
	}

	private fun assertFailureKeepsPicker(activity: MatrixShareTargetActivity) {
		val dialog = activity.getImageDialog()!!
		assertEquals(
			activity.getString(R.string.matrix_share_image_failed),
			dialog.findViewById<TextView>(android.R.id.message)!!.text.toString(),
		)
		assertNull(shadowOf(application).nextStartedActivity)
		assertFalse(activity.isFinishing)
		assertEquals("Room A", rooms(activity).adapter.getItem(0))
		dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		shadowOf(activity.mainLooper).idle()
		assertNull(activity.getImageDialog())
		shadowOf(rooms(activity)).performItemClick(0)
		assertNotNull(activity.getActiveConfirmDialog())
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun oversizedImageIsNotSent() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val stream = imageUri { zeroStream(ConnectorImageSender.MAX_IMAGE_BYTES + 1) }
		val activity = launchImage(stream).get()
		chooseRoomAndSend(activity)
		assertTrue(connector.sentImages.isEmpty())
		assertFailureKeepsPicker(activity)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun revokedGrantShowsFailure() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val activity = launchImage(imageUri { throw SecurityException("revoked") }).get()
		chooseRoomAndSend(activity)
		assertTrue(connector.sentImages.isEmpty())
		assertFailureKeepsPicker(activity)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun failedSendShowsFailureAndDoesNotRetryByItself() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		connector.sendResult = false
		val controller = launchImage(imageUri())
		chooseRoomAndSend(controller.get())
		controller.recreate()
		shadowOf(controller.get().mainLooper).idle()
		assertEquals(1, connector.sentImages.size)
		assertFailureKeepsPicker(controller.get())
		controller.recreate()
		shadowOf(controller.get().mainLooper).idle()
		assertNull(controller.get().getImageDialog())
		assertEquals(1, connector.sentImages.size)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun retrySendsTheSameImageToTheSameRoomOncePerTap() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		connector.sendResult = false
		val tasks = mutableListOf<Runnable>()
		var queue = false
		val controller = launchImage(
			imageUri(),
			Executor { if (queue) tasks.add(it) else it.run() },
		)
		chooseRoomAndSend(controller.get())
		controller.recreate()
		val activity = controller.get()
		shadowOf(activity.mainLooper).idle()

		queue = true
		val stale = activity.getImageDialog()!!.getButton(DialogInterface.BUTTON_POSITIVE)
		assertEquals(activity.getString(R.string.matrix_share_image_retry), stale.text.toString())
		stale.performClick()
		stale.performClick()
		shadowOf(activity.mainLooper).idle()
		tasks.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertTrue(tasks.isEmpty())
		assertEquals(2, connector.sentImages.size)
		assertFalse(activity.isFinishing)

		connector.sendResult = true
		activity.getImageDialog()!!.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		shadowOf(activity.mainLooper).idle()
		tasks.single().run()
		shadowOf(activity.mainLooper).idle()

		assertEquals(3, connector.sentImages.size)
		assertEquals(1, connector.sentImages.distinct().size)
		assertEquals(
			"!a:example.org",
			shadowOf(application).nextStartedActivity
				.getStringExtra(ConnectorConversationActivity.THREAD_ID),
		)
		assertTrue(activity.isFinishing)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun recreationDuringSendNeitherResendsNorLosesTheResult() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val tasks = mutableListOf<Runnable>()
		var queue = false
		val controller = launchImage(
			imageUri(),
			Executor { if (queue) tasks.add(it) else it.run() },
		)
		shadowOf(rooms(controller.get())).performItemClick(0)
		queue = true
		confirmSelectedRoom(controller.get())
		queue = false
		controller.recreate()
		val recreated = controller.get()
		shadowOf(recreated.mainLooper).idle()
		shadowOf(rooms(recreated)).performItemClick(0)
		assertNull(recreated.getActiveConfirmDialog())
		assertNotNull(recreated.getImageDialog())

		tasks.single().run()
		shadowOf(recreated.mainLooper).idle()
		assertEquals(1, connector.sentImages.size)
		assertTrue(recreated.isFinishing)
	}

	private fun png(width: Int, height: Int): ByteArray {
		val output = ByteArrayOutputStream()
		Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
			.compress(Bitmap.CompressFormat.PNG, 100, output)
		return output.toByteArray()
	}

	private fun preview(activity: MatrixShareTargetActivity) = activity.getActiveConfirmDialog()!!
		.findViewById<ImageView>(R.id.matrixShareImagePreview)!!

	@Test
	@Config(application = LifecycleApplication::class)
	fun confirmationShowsADownsampledPreviewDecodedOffTheUiThread() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val tasks = mutableListOf<Runnable>()
		var queue = false
		val bytes = png(2000, 1000)
		val activity = launchImage(
			imageUri { bytes.inputStream() },
			Executor { if (queue) tasks.add(it) else it.run() },
		).get()
		queue = true
		shadowOf(rooms(activity)).performItemClick(0)
		assertEquals(View.GONE, preview(activity).visibility)

		tasks.single().run()
		shadowOf(activity.mainLooper).idle()

		assertEquals(View.VISIBLE, preview(activity).visibility)
		val bitmap = (preview(activity).drawable as BitmapDrawable).bitmap
		val limit = MatrixShareTargetActivity.PREVIEW_MAX_DIMENSION
		assertTrue(bitmap.width in 1..limit && bitmap.height in 1..limit)
		assertTrue(connector.sentImages.isEmpty())
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun undecodableImageKeepsTheTextOnlyConfirmation() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val sources = listOf<() -> InputStream>(
			{ byteArrayOf(1, 2, 3, 4).inputStream() },
			{ throw SecurityException("revoked") },
		)
		for (source in sources) {
			val activity = launchImage(imageUri(source)).get()
			shadowOf(rooms(activity)).performItemClick(0)
			shadowOf(activity.mainLooper).idle()
			assertEquals(View.GONE, preview(activity).visibility)
			assertNull(preview(activity).drawable)
			val send = activity.getActiveConfirmDialog()!!
				.getButton(DialogInterface.BUTTON_POSITIVE)
			assertTrue(send.isEnabled)
		}
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun cancelledConfirmationNeitherReadsTheImageNorShowsALatePreview() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val tasks = mutableListOf<Runnable>()
		var queue = false
		var opened = 0
		val bytes = png(20, 10)
		var cancelDuringRead = {}
		val activity = launchImage(
			imageUri {
				opened++
				cancelDuringRead()
				bytes.inputStream()
			},
			Executor { if (queue) tasks.add(it) else it.run() },
		).get()
		queue = true
		fun cancel() {
			activity.getActiveConfirmDialog()!!
				.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
			shadowOf(activity.mainLooper).idle()
		}
		shadowOf(rooms(activity)).performItemClick(0)
		cancel()
		tasks.removeAt(0).run()
		assertEquals(0, opened)

		shadowOf(rooms(activity)).performItemClick(0)
		val stale = preview(activity)
		cancelDuringRead = ::cancel
		tasks.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(1, opened)
		assertNull(stale.drawable)
	}

	@Test fun imageShareRejectsNonContentAndOwnProviderUris() {
		assertTrue(show(imageShare(Uri.parse("file:///synthetic/image.png"))).isFinishing)
		val own = "content://${application.packageName}.connector.fileprovider/a.png"
		assertTrue(show(imageShare(Uri.parse(own))).isFinishing)
		assertFalse(show(imageShare(imageUri())).isFinishing)
		assertTrue(connector.sentImages.isEmpty())
	}

	@Test fun imageTargetIsOfferedOnlyWhenTheConnectorIsBuiltIn() {
		val handlers = application.packageManager.queryIntentActivities(
			Intent(Intent.ACTION_SEND).setType("image/jpeg").setPackage(application.packageName),
			0,
		).map { it.activityInfo.name }
		assertEquals(
			BuildConfig.MATRIX_CONNECTOR_ENABLED,
			MatrixShareTargetActivity::class.java.name in handlers,
		)
	}

	private fun fileShare(uri: Uri, type: String = "application/pdf") = imageShare(uri).setType(type)

	private fun launchFile(uri: Uri, type: String = "application/pdf") =
		launchImage(uri, intent = fileShare(uri, type)).get()

	@Test fun fileShareRejectsNonContentOwnProviderAndUnsupportedTypes() {
		assertTrue(show(fileShare(Uri.parse("file:///synthetic/file.pdf"))).isFinishing)
		val own = "content://${application.packageName}.connector.fileprovider/a.pdf"
		assertTrue(show(fileShare(Uri.parse(own))).isFinishing)
		assertTrue(show(fileShare(Uri.parse("content://0@${own.substring(10)}"))).isFinishing)
		assertTrue(show(fileShare(imageUri(), "message/rfc822")).isFinishing)
		for (type in listOf("application/pdf", "video/mp4", "audio/ogg")) {
			assertTrue(show(fileShare(Uri.parse(own), type)).isFinishing)
			val multiple = fileShare(imageUri(), type).setAction(Intent.ACTION_SEND_MULTIPLE)
			assertTrue(show(multiple).isFinishing)
		}
		assertFalse(show(fileShare(imageUri())).isFinishing)
		assertTrue(connector.sentFiles.isEmpty())
	}

	@Test fun fileTargetIsOfferedOnlyWhenTheConnectorIsBuiltIn() {
		val types = listOf(
			"application/pdf",
			"video/mp4",
			"audio/ogg",
			"text/plain",
			"text/csv",
			"text/x-vcard",
		)
		for (type in types) {
			val handlers = application.packageManager.queryIntentActivities(
				Intent(Intent.ACTION_SEND).setType(type).setPackage(application.packageName),
				0,
			).map { it.activityInfo.name }
			assertEquals(
				type,
				BuildConfig.MATRIX_CONNECTOR_ENABLED,
				MatrixShareTargetActivity::class.java.name in handlers,
			)
		}
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun videoAndAudioAreSentAsFilesOnlyAfterConfirmation() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		// The test provider reports no type, so the intent's type is what gets sent.
		val shared = mapOf(
			"video/mp4" to "video/mp4",
			"audio/ogg" to "audio/ogg",
			"video/*" to "application/octet-stream",
			"audio/*" to "application/octet-stream",
		)
		for ((type, sentType) in shared) {
			connector.sentFiles.clear()
			val activity = launchFile(imageUri(), type)
			shadowOf(rooms(activity)).performItemClick(0)
			assertTrue(type, connector.sentFiles.isEmpty())

			confirmSelectedRoom(activity)

			val sent = connector.sentFiles.single()
			assertEquals(listOf<Byte>(1, 2, 3), sent.bytes)
			assertEquals("document", sent.fileName)
			assertEquals(sentType, sent.mimeType)
			assertTrue(connector.sentImages.isEmpty())
		}
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun fileIsSentOnceOnlyAfterConfirmationAndCancelSendsNothing() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val activity = launchFile(imageUri())
		shadowOf(rooms(activity)).performItemClick(0)
		assertEquals(
			activity.getString(
				R.string.matrix_share_file_confirm_message,
				"Room A (!a:example.org)",
			),
			confirmMessage(activity),
		)
		assertNull(
			activity.getActiveConfirmDialog()!!
				.findViewById<ImageView>(R.id.matrixShareImagePreview),
		)
		activity.getActiveConfirmDialog()!!
			.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		shadowOf(activity.mainLooper).idle()
		assertTrue(connector.sentFiles.isEmpty())

		chooseRoomAndSend(activity)

		val sent = connector.sentFiles.single()
		assertEquals("!a:example.org", sent.threadId)
		assertEquals(listOf<Byte>(1, 2, 3), sent.bytes)
		assertEquals("document", sent.fileName)
		assertEquals("application/pdf", sent.mimeType)
		assertTrue(connector.sentImages.isEmpty())
		assertTrue(activity.isFinishing)
	}

	/** Answers metadata queries for the shared file; [row] may throw like a broken provider. */
	private fun namedFile(row: (Uri) -> Array<Any?>): Uri {
		val provider = object : ContentProvider() {
			override fun onCreate() = true
			override fun query(
				uri: Uri,
				projection: Array<out String>?,
				selection: String?,
				selectionArgs: Array<out String>?,
				sortOrder: String?,
			) = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
				.apply { addRow(row(uri)) }
			override fun getType(uri: Uri): String? = null
			override fun insert(uri: Uri, values: ContentValues?): Uri? = null
			override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
			override fun update(
				uri: Uri,
				values: ContentValues?,
				selection: String?,
				args: Array<out String>?,
			) = 0
		}
		ShadowContentResolver.registerProviderInternal("synthetic.files", provider)
		return Uri.parse("content://synthetic.files/1")
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun fileConfirmationNamesTheSanitizedFileAndItsSizeWhenKnown() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		var row = arrayOf<Any?>("../private/re\u202Eport.pdf", 2048L)
		var broken = false
		val activity = launchFile(namedFile { if (broken) error("synthetic") else row })
		val destination = "Room A (!a:example.org)"
		fun question(): String {
			shadowOf(rooms(activity)).performItemClick(0)
			shadowOf(activity.mainLooper).idle()
			return confirmMessage(activity)
		}
		assertEquals(
			activity.getString(
				R.string.connector_attach_confirm_file_details,
				"report.pdf",
				Formatter.formatFileSize(activity, 2048L),
				destination,
			),
			question(),
		)
		row = arrayOf("notes.txt", null)
		assertEquals(
			activity.getString(R.string.matrix_share_file_confirm_name, "notes.txt", destination),
			question(),
		)
		val generic = activity.getString(R.string.matrix_share_file_confirm_message, destination)
		row = arrayOf(null, 2048L)
		assertEquals(generic, question())
		broken = true
		assertEquals(generic, question())
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun dismissedOrReplacedFileConfirmationGetsNoLateDetails() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val tasks = mutableListOf<Runnable>()
		var queue = false
		var queries = 0
		var duringQuery = {}
		val uri = namedFile {
			queries++
			duringQuery()
			arrayOf("report.pdf", 1L)
		}
		val executor = Executor { if (queue) tasks.add(it) else it.run() }
		val activity = launchImage(uri, executor, fileShare(uri)).get()
		queue = true
		fun cancel() {
			activity.getActiveConfirmDialog()!!
				.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
			shadowOf(activity.mainLooper).idle()
		}
		shadowOf(rooms(activity)).performItemClick(0)
		cancel()
		tasks.removeAt(0).run()
		assertEquals(0, queries)

		shadowOf(rooms(activity)).performItemClick(0)
		val stale = activity.getActiveConfirmDialog()!!
		val before = confirmMessage(activity)
		duringQuery = {
			cancel()
			shadowOf(rooms(activity)).performItemClick(0)
		}
		tasks.removeAt(0).run()
		shadowOf(activity.mainLooper).idle()
		assertEquals(1, queries)
		val staleText = stale.findViewById<TextView>(android.R.id.message)!!.text.toString()
		assertEquals(before, staleText.substringBefore("\n\n"))
		assertEquals(before, confirmMessage(activity))
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun fileAtTheSizeLimitIsSentAndAWildcardTypeBecomesOctetStream() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val limit = ConnectorFileSender.MAX_FILE_BYTES
		chooseRoomAndSend(launchFile(imageUri { zeroStream(limit) }, "application/*"))
		val sent = connector.sentFiles.single()
		assertEquals(limit, sent.bytes.size)
		assertEquals("application/octet-stream", sent.mimeType)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun oversizedFileIsNotSent() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val activity = launchFile(imageUri { zeroStream(ConnectorFileSender.MAX_FILE_BYTES + 1) })
		chooseRoomAndSend(activity)
		assertTrue(connector.sentFiles.isEmpty())
		assertEquals(
			activity.getString(R.string.matrix_share_file_failed),
			activity.getImageDialog()!!.findViewById<TextView>(android.R.id.message)!!
				.text.toString(),
		)
		assertFalse(activity.isFinishing)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun failedFileSendIsRetriedOnlyByATap() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		connector.sendResult = false
		val activity = launchFile(imageUri())
		chooseRoomAndSend(activity)
		assertEquals(1, connector.sentFiles.size)

		connector.sendResult = true
		activity.getImageDialog()!!.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		shadowOf(activity.mainLooper).idle()

		assertEquals(2, connector.sentFiles.size)
		assertEquals(1, connector.sentFiles.distinct().size)
		assertTrue(activity.isFinishing)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun textFilesWithoutUsableTextAreSentOnlyAfterConfirmation() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val shared = mapOf(
			"text/plain" to "text/plain",
			"text/csv" to "text/csv",
			"text/x-vcard" to "text/x-vcard",
			"text/*" to "application/octet-stream",
		)
		for ((type, sentType) in shared) {
			for (text in listOf(null, " ")) {
				connector.sentFiles.clear()
				val uri = imageUri()
				val intent = fileShare(uri, type).putExtra(Intent.EXTRA_TEXT, text)
				val activity = launchImage(uri, intent = intent).get()
				shadowOf(rooms(activity)).performItemClick(0)
				assertTrue(type, connector.sentFiles.isEmpty())

				confirmSelectedRoom(activity)

				assertEquals(sentType, connector.sentFiles.single().mimeType)
				assertNull(ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"))
			}
		}
	}

	@Test fun usableTextWinsOverAStreamForEveryTextType() {
		connector.threads = listOf(room("!a:example.org", "Room A"))
		for (type in listOf("text/plain", "text/csv")) {
			ConnectorDraftStore.clearAll()
			val intent = fileShare(imageUri(), type).putExtra(Intent.EXTRA_TEXT, "synthetic text")
			val activity = show(intent)
			shadowOf(rooms(activity)).performItemClick(0)
			confirmSelectedRoom(activity)

			assertEquals(
				"synthetic text",
				ConnectorDraftStore.getDraft(ConnectorSources.MATRIX_ID, "!a:example.org"),
			)
			assertTrue(connector.sentFiles.isEmpty())
		}
	}

	@Test fun textStreamRefusesNonContentAndOwnProviderUris() {
		val own = "content://${application.packageName}.connector.fileprovider/a.txt"
		for (uri in listOf("file:///synthetic/a.txt", own)) {
			val intent = fileShare(Uri.parse(uri), "text/plain")
			assertTrue(uri, show(intent).isFinishing)
		}
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun unreadableTextStreamShowsFailure() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val activity = launchFile(imageUri { throw SecurityException("synthetic") }, "text/csv")
		chooseRoomAndSend(activity)

		assertTrue(connector.sentFiles.isEmpty())
		assertNotNull(activity.getImageDialog())
		assertFalse(activity.isFinishing)
	}

	@Test fun pickerPromptPromisesADraftOnlyForTextAlsoAfterFiltering() {
		connector.threads = listOf(room("!a:example.org", "Room A"))
		val cases = listOf(
			share() to R.string.matrix_share_choose_room,
			fileShare(imageUri()) to R.string.matrix_share_stream_choose_room,
			imageShare(imageUri()) to R.string.matrix_share_stream_choose_room,
		)
		for ((intent, prompt) in cases) {
			val activity = show(intent)
			assertEquals(activity.getString(prompt), status(activity))
			val filter = activity.findViewById<EditText>(R.id.matrixShareFilter)
			filter.setText("no such room")
			assertEquals(activity.getString(R.string.matrix_share_no_matches), status(activity))
			filter.setText("")
			assertEquals(activity.getString(prompt), status(activity))
		}
	}

	/** Synthetic images whose single byte is their position, typed like a real provider's. */
	private fun batchUris(count: Int) = (1..count).map { number ->
		val uri = Uri.parse("content://synthetic.images/batch/$number")
		shadowOf(application.contentResolver)
			.registerInputStreamSupplier(uri) { byteArrayOf(number.toByte()).inputStream() }
		uri
	}

	private fun batchShare(uris: List<Uri>) = Intent(Intent.ACTION_SEND_MULTIPLE)
		.setType("image/png")
		.putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))

	private fun launchBatch(count: Int, executor: Executor = Executor { it.run() }) =
		launchImage(Uri.EMPTY, executor, batchShare(batchUris(count)))

	private fun imageDialogText(activity: MatrixShareTargetActivity) = activity.getImageDialog()!!
		.findViewById<TextView>(android.R.id.message)!!.text.toString()

	@Test fun multipleShareAcceptsAtMostFiveForeignContentImages() {
		assertFalse(show(batchShare(batchUris(5))).isFinishing)
		assertTrue(show(batchShare(emptyList())).isFinishing)
		assertTrue(show(batchShare(batchUris(6))).isFinishing)
		assertEquals(
			application.getString(R.string.matrix_share_too_many_images, 5),
			ShadowToast.getTextOfLatestToast(),
		)
		val own = "content://${application.packageName}.connector.fileprovider/a.png"
		listOf("file:///synthetic/image.png", own).forEach {
			assertTrue(show(batchShare(batchUris(1) + Uri.parse(it))).isFinishing)
		}
		assertTrue(connector.sentImages.isEmpty())
	}

	private fun documents(uris: List<Uri>) = batchShare(uris).setType("application/pdf")

	@Test fun documentBatchesRequireOneToFiveForeignStreamsWithoutText() {
		assertFalse(show(documents(batchUris(5))).isFinishing)
		assertTrue(show(documents(emptyList())).isFinishing)
		assertTrue(show(documents(batchUris(6))).isFinishing)
		val own = "content://${application.packageName}.connector.fileprovider/a.pdf"
		for (uri in listOf("file:///synthetic/a.pdf", own)) {
			assertTrue(show(documents(batchUris(1) + Uri.parse(uri))).isFinishing)
		}
		assertTrue(show(documents(batchUris(2)).putExtra(Intent.EXTRA_TEXT, "text")).isFinishing)
	}

	@Test fun documentBatchFiltersFollowConnectorGate() {
		for (type in listOf("application/pdf", "text/csv", "audio/mpeg", "video/mp4")) {
			val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType(type)
				.setPackage(application.packageName)
			val handlers = application.packageManager.queryIntentActivities(intent, 0)
			assertEquals(
				type,
				BuildConfig.MATRIX_CONNECTOR_ENABLED,
				handlers.any { it.activityInfo.name == MatrixShareTargetActivity::class.java.name },
			)
		}
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun documentsConfirmNamesTogetherAndRetryOnlyUnreadableAndRejectedFiles() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val first = namedFile { arrayOf("../private/${it.lastPathSegment}.pdf", null) }
		val uris = listOf(first, first.buildUpon().path("2").build(), first.buildUpon().path("3").build())
		var readable = false
		uris.forEachIndexed { index, uri ->
			shadowOf(application.contentResolver).registerInputStreamSupplier(uri) {
				if (index == 1 && !readable) throw SecurityException("synthetic")
				byteArrayOf(index.toByte()).inputStream()
			}
		}
		connector.rejectedBytes = listOf<Byte>(2)
		val controller = launchImage(Uri.EMPTY, intent = documents(uris))
		val activity = controller.get()
		shadowOf(rooms(activity)).performItemClick(0)
		shadowOf(activity.mainLooper).idle()
		val message = confirmMessage(activity)
		assertTrue(message.contains("1.pdf\n2.pdf\n3.pdf"))
		assertFalse(message.contains("private"))
		assertTrue(connector.sentFiles.isEmpty())
		confirmSelectedRoom(activity)
		fun attempts() = connector.sentFiles.map { it.bytes.single().toInt() }
		assertEquals(listOf(0, 2), attempts())
		controller.recreate()
		val restored = controller.get()
		shadowOf(restored.mainLooper).idle()
		assertEquals(
			restored.resources.getQuantityString(R.plurals.matrix_share_files_failed, 3, 2, 3),
			imageDialogText(restored),
		)
		readable = true
		connector.rejectedBytes = null
		restored.getImageDialog()!!.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		shadowOf(restored.mainLooper).idle()
		assertEquals(listOf(0, 2, 1, 2), attempts())
		assertTrue(
			connector.sentFiles.all {
				it.fileName == "document" && it.mimeType == "application/pdf"
			},
		)
		assertTrue(restored.isFinishing)
	}

	@Test fun multipleShareRefusesElementsThatAreNotUris() {
		val strings = batchShare(emptyList())
			.putStringArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(batchUris(1)[0].toString()))
		assertTrue(show(strings).isFinishing)
		val numbers = batchShare(emptyList())
			.putIntegerArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(1))
		assertTrue(show(numbers).isFinishing)
		assertTrue(connector.sentImages.isEmpty())
	}

	@Test fun multipleImageTargetIsOfferedOnlyWhenTheConnectorIsBuiltIn() {
		val handlers = application.packageManager.queryIntentActivities(
			Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")
				.setPackage(application.packageName),
			0,
		).map { it.activityInfo.name }
		assertEquals(
			BuildConfig.MATRIX_CONNECTOR_ENABLED,
			MatrixShareTargetActivity::class.java.name in handlers,
		)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun imagesAreConfirmedByCountAndSentInOrderOnceAcrossRecreation() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val tasks = mutableListOf<Runnable>()
		var queue = false
		val controller = launchBatch(3) { if (queue) tasks.add(it) else it.run() }
		val activity = controller.get()
		shadowOf(rooms(activity)).performItemClick(0)
		assertEquals(
			activity.resources.getQuantityString(
				R.plurals.matrix_share_images_confirm_message,
				3,
				3,
				"Room A (!a:example.org)",
			),
			confirmMessage(activity),
		)
		assertNull(
			activity.getActiveConfirmDialog()!!
				.findViewById<ImageView>(R.id.matrixShareImagePreview),
		)
		assertTrue(connector.sentImages.isEmpty())
		queue = true
		confirmSelectedRoom(activity)
		queue = false
		controller.recreate()
		val recreated = controller.get()
		shadowOf(recreated.mainLooper).idle()
		shadowOf(rooms(recreated)).performItemClick(0)
		assertNull(recreated.getActiveConfirmDialog())

		tasks.single().run()
		shadowOf(recreated.mainLooper).idle()
		assertEquals(
			listOf<Byte>(1, 2, 3),
			connector.sentImages.map { it.bytes.single() },
		)
		assertTrue(recreated.isFinishing)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun partialFailureIsCountedWithoutRetryAndOkOpensTheRoom() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		connector.rejectedBytes = listOf<Byte>(2)
		val controller = launchBatch(3)
		chooseRoomAndSend(controller.get())
		controller.recreate()
		val activity = controller.get()
		shadowOf(activity.mainLooper).idle()
		assertEquals(3, connector.sentImages.size)
		assertEquals(
			activity.resources.getQuantityString(R.plurals.matrix_share_images_failed, 3, 1, 3),
			imageDialogText(activity),
		)
		val dialog = activity.getImageDialog()!!
		assertFalse(dialog.getButton(DialogInterface.BUTTON_POSITIVE).isShown)
		assertFalse(activity.isFinishing)
		dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		shadowOf(activity.mainLooper).idle()
		assertTrue(activity.isFinishing)
		assertEquals(3, connector.sentImages.size)
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun completeBatchFailureKeepsThePicker() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		connector.sendResult = false
		val activity = launchBatch(2).get()
		chooseRoomAndSend(activity)
		assertEquals(
			activity.resources.getQuantityString(R.plurals.matrix_share_images_failed, 2, 2, 2),
			imageDialogText(activity),
		)
		activity.getImageDialog()!!.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		shadowOf(activity.mainLooper).idle()
		assertFalse(activity.isFinishing)
		assertEquals(2, connector.sentImages.size)
	}

	private fun thumbnails(activity: MatrixShareTargetActivity): List<ImageView> {
		val row = activity.getActiveConfirmDialog()!!
			.findViewById<LinearLayout>(R.id.matrixShareThumbnails)!!
		return (0 until row.childCount).map { row.getChildAt(it) as ImageView }
	}

	/** Valid synthetic PNGs; [onOpen] is told each one's position before it is read. */
	private fun pngUris(count: Int, onOpen: (Int) -> Unit): List<Uri> {
		val bytes = png(2000, 1000)
		return (1..count).map { number ->
			val uri = Uri.parse("content://synthetic.images/thumbnail/$number")
			shadowOf(application.contentResolver).registerInputStreamSupplier(uri) {
				onOpen(number)
				bytes.inputStream()
			}
			uri
		}
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun multipleShareShowsFiveThumbnailsAndSkipsAnUnreadableOne() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val tasks = mutableListOf<Runnable>()
		var queue = false
		val uris = pngUris(5) { if (it == 2) throw SecurityException("revoked") }
		val activity = launchImage(
			Uri.EMPTY,
			Executor { if (queue) tasks.add(it) else it.run() },
			batchShare(uris),
		).get()
		queue = true
		shadowOf(rooms(activity)).performItemClick(0)
		assertEquals(List(5) { View.GONE }, thumbnails(activity).map { it.visibility })

		tasks.single().run()
		shadowOf(activity.mainLooper).idle()

		val shown = thumbnails(activity)
		assertEquals(
			listOf(View.VISIBLE, View.GONE, View.VISIBLE, View.VISIBLE, View.VISIBLE),
			shown.map { it.visibility },
		)
		assertNull(shown[1].drawable)
		val bitmap = (shown[4].drawable as BitmapDrawable).bitmap
		val limit = MatrixShareTargetActivity.PREVIEW_MAX_DIMENSION
		assertTrue(bitmap.width in 1..limit && bitmap.height in 1..limit)
		assertTrue(
			activity.getActiveConfirmDialog()!!
				.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled,
		)
		assertTrue(connector.sentImages.isEmpty())
	}

	@Test
	@Config(application = LifecycleApplication::class)
	fun dismissDuringThumbnailDecodeStopsReadingAndShowsNothingLate() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val tasks = mutableListOf<Runnable>()
		var queue = false
		val opened = mutableListOf<Int>()
		var onSecond = {}
		val uris = pngUris(3) {
			opened.add(it)
			if (it == 2) onSecond()
		}
		val activity = launchImage(
			Uri.EMPTY,
			Executor { if (queue) tasks.add(it) else it.run() },
			batchShare(uris),
		).get()
		queue = true
		shadowOf(rooms(activity)).performItemClick(0)
		val stale = thumbnails(activity)
		onSecond = {
			activity.getActiveConfirmDialog()!!
				.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
			shadowOf(activity.mainLooper).idle()
		}
		tasks.single().run()
		shadowOf(activity.mainLooper).idle()

		assertEquals(listOf(1, 2), opened)
		assertNull(stale[1].drawable)
		assertNull(stale[2].drawable)
		assertTrue(connector.sentImages.isEmpty())
	}

	private val shortcuts get() = application.getSystemService(ShortcutManager::class.java)!!

	private fun pinRoom() {
		val pin = ShortcutInfo.Builder(application, "matrix-room:!garden:example.org")
			.setShortLabel("Garden")
			.setIntent(Intent(Intent.ACTION_VIEW))
			.build()
		shadowOf(shortcuts).setIsRequestPinShortcutSupported(true)
		assertTrue(shortcuts.requestPinShortcut(pin, null))
	}

	private fun shortcutContext(manager: ShortcutManager) = object : ContextWrapper(application) {
		override fun getSystemService(name: String): Any? =
			if (name == SHORTCUT_SERVICE) manager else super.getSystemService(name)
	}

	@Test
	@Config(sdk = [30])
	fun signOutDuringRefreshRemovesTheNewlyPublishedRoom() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		pinRoom()
		val pin = shortcuts.pinnedShortcuts.single()
		val manager = mock(ShortcutManager::class.java)
		val context = shortcutContext(manager)
		val cleanup = FutureTask { ConnectorRoomShortcut.disableAll(context) }
		`when`(manager.maxShortcutCountPerActivity).thenReturn(4)
		`when`(manager.dynamicShortcuts).thenReturn(emptyList(), listOf(pin))
		`when`(manager.pinnedShortcuts).thenAnswer {
			// Start sign-out while refresh has an enabled pin and has yet to publish it.
			Thread(cleanup).start()
			try {
				cleanup.get(500, TimeUnit.MILLISECONDS)
			} catch (_: TimeoutException) {
				// Cleanup waits for refresh to release the lock.
			}
			listOf(pin)
		}.thenReturn(listOf(pin))

		ConnectorRoomShortcut.refreshShareTargets(context)
		cleanup.get(5, TimeUnit.SECONDS)
		val order = inOrder(manager)
		order.verify(manager).addDynamicShortcuts(argThat { it.single().id == pin.id })
		order.verify(manager).removeDynamicShortcuts(listOf(pin.id))
	}

	@Test
	@Config(sdk = [30])
	fun onlyPinnedRoomsArePublishedUntilSignOut() {
		// Robolectric 4.8 stores a pinned dynamic shortcut only in its pinned collection.
		val manager = mock(ShortcutManager::class.java)
		val context = shortcutContext(manager)
		`when`(manager.maxShortcutCountPerActivity).thenReturn(4)
		ConnectorRoomShortcut.refreshShareTargets(context)
		verify(manager, never()).addDynamicShortcuts(argThat { true })
		pinRoom()
		val pin = shortcuts.pinnedShortcuts.single()
		`when`(manager.pinnedShortcuts).thenReturn(listOf(pin))
		ConnectorRoomShortcut.refreshShareTargets(context)
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			verify(manager, never()).addDynamicShortcuts(argThat { true })
			return
		}
		verify(manager).addDynamicShortcuts(
			argThat {
				it.single().id == pin.id &&
					it.single().categories == setOf("org.briarproject.briar.MATRIX_ROOM")
			},
		)
		`when`(manager.dynamicShortcuts).thenReturn(listOf(pin))
		ConnectorRoomShortcut.disableAll(context)
		verify(manager).removeDynamicShortcuts(listOf(pin.id))
	}

	@Test
	@Config(sdk = [30])
	fun directShareRequiresAPinAndCurrentRoomAndStillAsksForConfirmation() {
		val garden = room("!garden:example.org", "Garden")
		val other = room("!other:example.org", "Other")
		connector.threads = listOf(other, garden)
		val direct = share().putExtra(Intent.EXTRA_SHORTCUT_ID, "matrix-room:" + garden.threadId)
		assertNull(show(direct).getActiveConfirmDialog())
		pinRoom()
		val activity = show(direct)
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			assertNull(activity.getActiveConfirmDialog())
			return
		}
		assertTrue(confirmMessage(activity).contains("Garden"))
		assertEquals(1, rooms(activity).checkedItemPosition)
		assertNull(show(direct, savedInstanceState = Bundle()).getActiveConfirmDialog())
		connector.threads = listOf(other)
		val left = show(direct)
		assertNull(left.getActiveConfirmDialog())
		assertEquals(left.getString(R.string.matrix_share_selected_room_unavailable), status(left))
	}

	@Test
	@Config(sdk = [30])
	fun pinConfirmedAfterSignOutIsNeverPublished() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val manager = mock(ShortcutManager::class.java)
		val context = shortcutContext(manager)
		`when`(manager.isRequestPinShortcutSupported).thenReturn(true)
		`when`(manager.maxShortcutCountPerActivity).thenReturn(4)
		val requested = mutableListOf<ShortcutInfo>()
		`when`(manager.requestPinShortcut(any(), any())).thenAnswer {
			requested.add(it.getArgument(0))
		}
		val threadId = "!garden:example.org"
		ConnectorRoomShortcut.request(context, threadId, "Garden")
		ConnectorRoomShortcut.disableAll(context)
		// The launcher accepts the pin only now.
		val late = requested.single()
		`when`(manager.pinnedShortcuts).thenReturn(listOf(late))
		RoomPinnedReceiver().onReceive(context, Intent())
		verify(manager, never()).addDynamicShortcuts(argThat { true })
		verify(manager).disableShortcuts(listOf(late.id), "Signed out of Matrix")
		val direct = Intent().putExtra(Intent.EXTRA_SHORTCUT_ID, late.id)
		assertNull(ConnectorRoomShortcut.sharedRoom(context, direct))

		// Pinning again in a later session publishes the room.
		ConnectorRoomShortcut.request(context, threadId, "Garden")
		`when`(manager.pinnedShortcuts).thenReturn(listOf(requested.last()))
		RoomPinnedReceiver().onReceive(context, Intent())
		verify(manager).addDynamicShortcuts(argThat { it.single().id == late.id })
		assertEquals(threadId, ConnectorRoomShortcut.sharedRoom(context, direct))
	}

	@Test fun beforeAndroidTenPinsStayOnTheLauncherOnly() {
		pinRoom()
		ConnectorRoomShortcut.refreshShareTargets(application)
		assertTrue(shortcuts.dynamicShortcuts.isEmpty())
		connector.threads = listOf(room("!garden:example.org", "Garden"))
		val direct = share().putExtra(Intent.EXTRA_SHORTCUT_ID, "matrix-room:!garden:example.org")
		assertNull(show(direct).getActiveConfirmDialog())
	}
}
