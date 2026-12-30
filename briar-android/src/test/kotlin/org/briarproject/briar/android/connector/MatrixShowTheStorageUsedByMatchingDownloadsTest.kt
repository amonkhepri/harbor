package org.briarproject.briar.android.connector

import android.app.Application
import android.text.format.Formatter
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.RadioGroup
import android.widget.EditText
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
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
// Tall enough to lay out every row with its stacked actions.
@Config(sdk = [21], application = Application::class, qualifiers = "h2000dp")
class MatrixShowTheStorageUsedByMatchingDownloadsTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val room = "!room:example.org"
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var dir: File

	@Before fun setUp() {
		val app = RuntimeEnvironment.getApplication()
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		activity.saveFile = ConnectorSaveFileState()
		activity.ioExecutor = Executor { it.run() }
		val base = ConnectorConversationActivity.ATTACHMENTS_DIR_NAME
		dir = File(activity.cacheDir, "$base/matching-storage").apply { mkdirs() }
		val items = listOf(
			item("map.png", 1, "Alice", "image/png"),
			item("notes.txt", 2, "Alice", "text/plain"),
			item("art.png", 3, "Bob", "image/png"),
			item("gone.png", 4, "Alice", "image/png"),
		)
		check(items.last().downloadedFile!!.delete())
		val list = org.briarproject.briar.android.view.BriarRecyclerView(activity)
		list.setLayoutManager(androidx.recyclerview.widget.LinearLayoutManager(activity))
		val button = android.widget.ImageButton(activity)
		mapOf(
			"list" to list, "composeBar" to android.widget.FrameLayout(activity),
			"composeText" to EditText(activity), "attachButton" to button, "fileButton" to button,
			"findCount" to TextView(activity), "findPrevious" to button, "findNext" to button,
			"sourceName" to "Matrix", "threadId" to room, "connector" to connector,
			"messageState" to ConnectorConversationMessageListState(items),
		).forEach { (name, value) -> field(name).set(activity, value) }
		activity.showDownloadedFiles()
		idle()
	}

	@After fun tearDown() = check(dir.deleteRecursively())

	@Test fun visibleStorageFollowsSenderAndTypeWhileRoomTotalStaysFixed() {
		assertEquals(View.GONE, summary().visibility)
		filter("alice")
		assertStorage(2, 3L)
		val header = summary().parent as ViewGroup
		val kinds = (0 until header.childCount).map(header::getChildAt)
			.filterIsInstance<RadioGroup>().single()
		kinds.getChildAt(DownloadedFileKind.IMAGES.ordinal).performClick()
		assertStorage(1, 1L)
		filter("notes")
		assertStorage(0, 0L)
		filter("")
		assertStorage(2, 4L)
		kinds.getChildAt(DownloadedFileKind.ALL.ordinal).performClick()
		assertEquals(View.GONE, summary().visibility)
	}

	private fun summary() = dialog().findViewById<TextView>(android.R.id.summary)!!

	private fun assertStorage(count: Int, bytes: Long) {
		assertEquals(count, dialog().listView!!.adapter.count)
		assertEquals(View.VISIBLE, summary().visibility)
		val size = Formatter.formatFileSize(activity, bytes)
		assertEquals(
			activity.getString(R.string.matrix_downloaded_visible_storage, count, size),
			summary().text,
		)
		val total = Formatter.formatFileSize(activity, 6L)
		assertEquals(
			activity.getString(R.string.connector_downloaded_total, 3, total),
			dialog().findViewById<TextView>(android.R.id.title)!!.text,
		)
	}

	private fun item(name: String, index: Int, sender: String, mime: String) =
		ConnectorConversationMessageItem(
			ConnectorSources.MATRIX, room, "\$m$index", 1_000L + index, false, name,
			ConnectorMessageType.FILE,
			sender = sender,
			attachment = ConnectorAttachmentMetadata(name, mime, 9L, "mxc://a/$index"),
			downloadState = ConnectorDownloadState.DOWNLOADED,
			downloadedFile = File(dir, name).apply { writeBytes(ByteArray(index)) },
		)

	private fun dialog() = activity.activeDownloadedFilesDialog!!

	private fun filter(query: String) {
		dialog().findViewById<EditText>(android.R.id.edit)!!.setText(query)
		idle()
	}

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
