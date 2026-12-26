package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Button
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.platform.app.InstrumentationRegistry
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorDownloadedFilesShareTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val room = "!room:example.org"
	private val work = mutableListOf<Runnable>()
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var file: File
	private lateinit var item: ConnectorConversationMessageItem

	@Before fun setUp() {
		val app = RuntimeEnvironment.getApplication()
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val list = org.briarproject.briar.android.view.BriarRecyclerView(activity)
		list.setLayoutManager(androidx.recyclerview.widget.LinearLayoutManager(activity))
		val root = android.widget.FrameLayout(activity).apply { id = android.R.id.content }
		root.addView(list)
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		val button = android.widget.ImageButton(activity)
		mapOf(
			"list" to list, "composeBar" to root,
			"composeText" to android.widget.EditText(activity),
			"attachButton" to button, "fileButton" to button,
			"findCount" to android.widget.TextView(activity),
			"findPrevious" to button, "findNext" to button,
			"sourceName" to "Matrix", "threadId" to room, "connector" to connector,
		).forEach { (name, value) -> field(name).set(activity, value) }
		activity.ioExecutor = Executor { work.add(it) }
		val base = ConnectorConversationActivity.ATTACHMENTS_DIR_NAME
		val dir = File(activity.cacheDir, "$base/share").apply { mkdirs() }
		file = File(dir, "cached.pdf").apply { writeText("synthetic") }
		item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX, room, "\$m1", 1_000L, false, "report.pdf",
			ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				"report.pdf", "application/pdf", 9L, "mxc://example.org/1",
			),
			downloadState = ConnectorDownloadState.DOWNLOADED, downloadedFile = file,
		)
		show(item)
	}

	@After fun tearDown() {
		file.parentFile!!.deleteRecursively()
		// FileProvider caches roots statically; later tests get a different cache dir.
		val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
		(cache.get(null) as MutableMap<*, *>).clear()
	}

	@Test fun shareHandsTheRowFileToTheChooser() {
		val button = openShareButton()
		assertEquals(activity.getString(R.string.connector_conversation_share_file), button.text)
		assertTrue(button.contentDescription.startsWith("Share report.pdf"))
		button.performClick()
		runWork()
		assertNull(activity.activeDownloadedFilesDialog)
		val chooser = shadowOf(activity).nextStartedActivity
		assertEquals(Intent.ACTION_CHOOSER, chooser.action)
		val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(Intent.ACTION_SEND, send.action)
		assertEquals("application/pdf", send.type)
		assertEquals("content", send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!.scheme)
		assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
	}

	@Test fun missingFileIsReportedAndNotShared() {
		val button = openShareButton()
		assertTrue(file.delete())
		button.performClick()
		runWork()
		assertUnavailable()
		val state = field("messageState").get(activity) as ConnectorConversationMessageListState
		assertEquals(ConnectorDownloadState.IDLE, state.messages.single().downloadState)
	}

	@Test fun deletedMessageIsNotShared() {
		val button = openShareButton()
		show()
		button.performClick()
		runWork()
		assertUnavailable()
	}

	@Test fun roomSwitchWhileTheListIsOpenOrTheFileIsCheckedSharesNothing() {
		val button = openShareButton()
		field("threadId").set(activity, "!other:example.org")
		button.performClick()
		assertTrue(work.isEmpty())

		field("threadId").set(activity, room)
		openShareButton().performClick()
		assertEquals(1, work.size)
		// A room switch replaces the message state before the queued check finishes.
		field("threadId").set(activity, "!other:example.org")
		show()
		runWork()
		assertNull(shadowOf(activity).nextStartedActivity)
	}

	@Test fun executableFileIsRefused() {
		// ELF magic behind a harmless name and MIME type.
		file.writeBytes(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))
		openShareButton().performClick()
		runWork()
		assertNull(shadowOf(activity).nextStartedActivity)
	}

	@Config(qualifiers = "w320dp-h640dp")
	@Test fun dpadReachesShareBetweenSaveAndRemove() {
		activity.showDownloadedFiles()
		idle()
		val dialog = activity.activeDownloadedFilesDialog!!
		val row = dialog.listView!!.getChildAt(0) as ViewGroup
		InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
		assertTrue(row.getChildAt(0).requestFocus())
		for (index in 1..3) {
			for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
				dialog.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_DOWN))
			}
			idle()
			assertTrue("target $index", row.getChildAt(index).isFocused)
		}
		val share = activity.getString(R.string.connector_conversation_share_file)
		assertEquals(share, (row.getChildAt(2) as Button).text.toString())
	}

	private fun openShareButton(): Button {
		activity.showDownloadedFiles()
		idle()
		val list = activity.activeDownloadedFilesDialog!!.listView!!
		return (list.getChildAt(0) as ViewGroup).getChildAt(2) as Button
	}

	private fun runWork() {
		idle()
		while (work.isNotEmpty()) work.removeAt(0).run()
		idle()
	}

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private fun assertUnavailable() {
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals(
			activity.getString(R.string.connector_downloaded_file_unavailable),
			ShadowToast.getTextOfLatestToast(),
		)
	}

	private fun show(vararg items: ConnectorConversationMessageItem) =
		field("messageState").set(activity, ConnectorConversationMessageListState(items.toList()))

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
