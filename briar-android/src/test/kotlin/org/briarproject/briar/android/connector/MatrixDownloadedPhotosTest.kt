package org.briarproject.briar.android.connector

import android.app.Application
import android.graphics.Bitmap
import android.view.View
import android.os.Looper
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.TextView
import androidx.appcompat.view.menu.MenuBuilder
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.ViewModelProvider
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
class MatrixDownloadedPhotosTest {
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
		dir = File(activity.cacheDir, "$base/photos").apply { mkdirs() }

		items = listOf(
			item("report.pdf", "application/pdf", 0),
			item("lake.jpg", null, 1).copy(type = ConnectorMessageType.PHOTO),
		)
		show(items)
		activity.showDownloadedFiles()
		idle()
	}

	@After fun tearDown() {
		dir.deleteRecursively()
	}

	@Test fun imagesIncludesPhotoWithoutMimeAndOpensItInViewer() {
		assertRows("lake.jpg", "report.pdf")
		assertTotal(2, 18L)
		choose(R.string.matrix_downloaded_kind_images)
		assertRows("lake.jpg")
		row(0).getChildAt(0).performClick()
		val intent = shadowOf(activity).nextStartedActivity
		assertEquals(ConnectorImageViewerActivity::class.java.name, intent.component!!.className)
		assertEquals(
			items.last().downloadedFile!!.absolutePath,
			intent.getStringExtra(ConnectorImageViewerActivity.EXTRA_IMAGE_PATH),
		)
	}

	@Test fun showInChatScrollsToPhotoAfterDateAndDocument() {
		val timeline = Mockito.mock(org.briarproject.briar.android.view.BriarRecyclerView::class.java)
		field("list").set(activity, timeline)
		val adapter = field("adapter").get(activity) as ConnectorConversationAdapter
		adapter.submitList(items.toTimelineRows())
		row(0).getChildAt(4).performClick()
		Mockito.verify(timeline).scrollToPosition(2)
	}

	@Test fun removePhotoUpdatesTotalAndLeavesDocument() {
		row(0).getChildAt(3).performClick()
		runWork()
		assertTrue(!items.last().downloadedFile!!.exists())
		assertTrue(items.first().downloadedFile!!.exists())
		assertRows("report.pdf")
		assertTotal(1, 9L)
	}

	@Test fun removePhotoAlsoDeletesItsRotatedCopy() {
		org.junit.Assume.assumeTrue(org.briarproject.briar.BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val photo = items.last().downloadedFile!!
		shareRotatedCopy(photo)
		val copy = File(dir, "rotated/lake-rotated.png")
		assertTrue(copy.isFile)

		row(0).getChildAt(3).performClick()
		runWork()

		assertTrue(!copy.parentFile!!.exists())
		assertTrue(items.first().downloadedFile!!.exists())
	}

	@Test fun removeAllDeletesBothCachedFiles() {
		dialog().getButton(android.content.DialogInterface.BUTTON_NEUTRAL).performClick()
		idle()
		dialog().getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
		runWork()
		assertTrue(items.none { it.downloadedFile!!.exists() })
	}

	private fun shareRotatedCopy(photo: File) {
		val viewer = Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(activity, photo),
		).get()
		viewer.setTheme(R.style.BriarTheme_ActionBarOverlay)
		viewer.ioExecutor = Executor { it.run() }
		val bitmap = Bitmap.createBitmap(1, 2, Bitmap.Config.ARGB_8888)
		ViewModelProvider(viewer)[ConnectorImageViewerState::class.java].image.value =
			ImageState.Loaded(bitmap, 2, 1, "image/jpeg", quarterTurns = 1)
		val menu = MenuBuilder(viewer).also { viewer.onCreateOptionsMenu(it) }
		assertTrue(menu.performIdentifierAction(R.string.matrix_image_share_rotated, 0))
		idle()
	}

	private fun assertTotal(count: Int, bytes: Long) {
		val size = android.text.format.Formatter.formatFileSize(activity, bytes)
		val title = dialog().findViewById<TextView>(android.R.id.title)!!
		assertEquals(activity.getString(R.string.connector_downloaded_total, count, size), title.text)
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
