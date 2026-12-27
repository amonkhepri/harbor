package org.briarproject.briar.android.connector

import android.app.Application
import android.view.View
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.RadioButton
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
// Tall enough to lay out a second row with all of its stacked actions.
@Config(sdk = [21], application = Application::class, qualifiers = "h1000dp")
class MatrixFileKindTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val room = "!room:example.org"
	private val work = mutableListOf<Runnable>()
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var connector: ReadOnlyConnector
	private lateinit var dir: File
	private lateinit var items: List<ConnectorConversationMessageItem>

	@Before fun setUp() {
		val app = RuntimeEnvironment.getApplication()
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val list = org.briarproject.briar.android.view.BriarRecyclerView(activity)
		list.setLayoutManager(androidx.recyclerview.widget.LinearLayoutManager(activity))
		val root = android.widget.FrameLayout(activity).apply { id = android.R.id.content }
		root.addView(list)
		connector = Mockito.mock(ReadOnlyConnector::class.java)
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
		activity.saveFile = ConnectorSaveFileState()
		activity.ioExecutor = Executor { work.add(it) }
		val base = ConnectorConversationActivity.ATTACHMENTS_DIR_NAME
		dir = File(activity.cacheDir, "$base/kind").apply { mkdirs() }
		// Listed newest first: unknown, doc.pdf, b.jpg, a.png.
		items = listOf(
			"a.png" to "image/png",
			"b.jpg" to "IMAGE/JPEG",
			"doc.pdf" to "application/pdf",
			"unknown.png" to null,
		).mapIndexed { index, (name, mime) -> item(name, mime, index) }
		show(items)
		activity.showDownloadedFiles()
		idle()
	}

	@After fun tearDown() {
		dir.deleteRecursively()
		// FileProvider caches roots statically; later tests get a different cache dir.
		val cache = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
			.apply { isAccessible = true }
		(cache.get(null) as MutableMap<*, *>).clear()
	}

	@Test fun onlyASanitizedImageTypeCountsAsAnImage() {
		val images = listOf("image/png", " Image/SVG+xml ")
		val others = listOf(null, "", "image", "image/", "image/png; a=b", "video/mp4")
		for (mime in images + others) {
			assertTrue(DownloadedFileKind.ALL.matches(mime))
			assertEquals(mime, mime in images, DownloadedFileKind.IMAGES.matches(mime))
			assertEquals(mime, mime in others, DownloadedFileKind.OTHER.matches(mime))
		}
	}

	@Test fun choicesSplitTheRowsAndCombineWithTheNameQuery() {
		assertRows("unknown.png", "doc.pdf", "b.jpg", "a.png")
		choose(R.string.matrix_downloaded_kind_images)
		assertRows("b.jpg", "a.png")
		filter("png")
		assertRows("a.png")
		choose(R.string.matrix_downloaded_kind_other)
		assertRows("unknown.png")
		choose(R.string.matrix_downloaded_kind_all)
		assertRows("unknown.png", "a.png")
	}

	@Test fun removingTheLastVisibleMatchKeepsTheChoiceAndReportsNoMatches() {
		choose(R.string.matrix_downloaded_kind_images)
		filter("png")
		(row(0).getChildAt(3) as Button).performClick()
		runWork()
		assertTrue(!items[0].downloadedFile!!.exists() && dialog().isShowing)
		assertRows()
		val notice = dialog().findViewById<TextView>(android.R.id.empty)!!
		assertEquals(View.VISIBLE, notice.visibility)
		filter("")
		assertRows("b.jpg")
	}

	private fun choose(label: Int) {
		val views = ArrayList<View>()
		dialog().window!!.decorView
			.findViewsWithText(views, activity.getString(label), View.FIND_VIEWS_WITH_TEXT)
		views.filterIsInstance<RadioButton>().single().performClick()
		idle()
	}

	private fun item(name: String, mime: String?, index: Int): ConnectorConversationMessageItem {
		val file = File(dir, name).apply { writeText("synthetic") }
		return ConnectorConversationMessageItem(
			ConnectorSources.MATRIX, room, "\$m$index", 1_000L + index, false, name,
			ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(name, mime, 9L, "mxc://example.org/$index"),
			downloadState = ConnectorDownloadState.DOWNLOADED, downloadedFile = file,
		)
	}

	private fun dialog() = activity.activeDownloadedFilesDialog!!

	private fun filter(query: String) {
		dialog().findViewById<EditText>(android.R.id.edit)!!.setText(query)
		idle()
	}

	private fun row(index: Int) = dialog().listView!!.getChildAt(index) as ViewGroup

	private fun assertRows(vararg names: String) {
		val adapter = dialog().listView!!.adapter
		val shown = (0 until adapter.count)
			.map { adapter.getItem(it).toString().substringBefore(",").substringBefore(" ") }
		assertEquals(names.toList(), shown)
	}

	private fun runWork() {
		idle()
		while (work.isNotEmpty()) work.removeAt(0).run()
		idle()
	}

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private fun show(shown: List<ConnectorConversationMessageItem>) =
		field("messageState").set(activity, ConnectorConversationMessageListState(shown))

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
