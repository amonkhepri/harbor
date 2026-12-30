package org.briarproject.briar.android.connector

import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixDownloadsEnterTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val room = "!room:example.org"
	private val connector = Mockito.mock(ReadOnlyConnector::class.java)
	private val work = mutableListOf<Runnable>() // queued opens, never run
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var dir: File

	@Before fun setUp() {
		val app = RuntimeEnvironment.getApplication()
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		activity.ioExecutor = Executor { work.add(it) }
		val base = ConnectorConversationActivity.ATTACHMENTS_DIR_NAME
		dir = File(activity.cacheDir, "$base/enter").apply { mkdirs() }
		val list = org.briarproject.briar.android.view.BriarRecyclerView(activity)
		list.setLayoutManager(androidx.recyclerview.widget.LinearLayoutManager(activity))
		val button = android.widget.ImageButton(activity)
		val items = listOf("alice.txt", "bob.txt").mapIndexed(::item)
		mapOf(
			"list" to list, "composeBar" to android.widget.FrameLayout(activity),
			"composeText" to EditText(activity), "attachButton" to button, "fileButton" to button,
			"findCount" to EditText(activity), "findPrevious" to button, "findNext" to button,
			"sourceName" to "Matrix", "threadId" to room, "connector" to connector,
			"messageState" to ConnectorConversationMessageListState(items),
		).forEach { (name, value) -> field(name).set(activity, value) }
		show()
	}

	@Test fun onlyASingleShownRowOpensOncePerPress() {
		for (query in listOf("", "carol")) {
			filter(query)
			field().onEditorAction(EditorInfo.IME_ACTION_DONE)
			press(KeyEvent.KEYCODE_ENTER)
			assertNotNull(activity.activeDownloadedFilesDialog)
			assertEquals(0, work.size)
		}
		filter("bob")
		assertEquals(EditorInfo.IME_ACTION_DONE, field().imeOptions)
		field().onEditorAction(EditorInfo.IME_ACTION_DONE)
		assertOpened()
		for (key in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
			show()
			filter("alice")
			press(key, repeat = 1)
			assertEquals(0, work.size)
			val field = field()
			press(key)
			field.dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, key, 1))
			assertOpened()
		}
	}

	@Test fun endedSessionAndRemovedFileAreNotOpened() {
		filter("bob")
		Mockito.`when`(connector.isEnabled()).thenReturn(false)
		press(KeyEvent.KEYCODE_ENTER)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		check(File(dir, "bob.txt").delete())
		press(KeyEvent.KEYCODE_ENTER)
		assertEquals(0, work.size)
	}

	private fun item(index: Int, name: String) = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX, room, "\$m$index", 1_000L + index, false, name,
		ConnectorMessageType.FILE,
		attachment = ConnectorAttachmentMetadata(name, "text/plain", 9L, "mxc://a/$index"),
		downloadState = ConnectorDownloadState.DOWNLOADED,
		downloadedFile = File(dir, name).apply { writeText("synthetic") },
	)

	private fun field() =
		activity.activeDownloadedFilesDialog!!.findViewById<EditText>(android.R.id.edit)!!

	private fun show() {
		activity.showDownloadedFiles()
		idle()
	}

	private fun filter(query: String) {
		field().setText(query)
		idle()
	}

	private fun press(key: Int, repeat: Int = 0) {
		field().dispatchKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, key, repeat))
		idle()
	}

	private fun assertOpened() {
		idle()
		assertNull(activity.activeDownloadedFilesDialog)
		assertEquals(1, work.size)
		work.clear()
	}

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
