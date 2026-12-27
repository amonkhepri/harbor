package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Looper
import android.text.format.Formatter
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixLargestFirstTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val room = "!room:example.org"
	private val work = mutableListOf<Runnable>()
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var dir: File

	@Before fun setUp() {
		clearFileProviderRoots()
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val list = BriarRecyclerView(activity).apply { setLayoutManager(LinearLayoutManager(activity)) }
		val root = FrameLayout(activity).apply { id = android.R.id.content }.also { it.addView(list) }
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		val button = ImageButton(activity)
		mapOf(
			"list" to list, "composeBar" to root, "composeText" to EditText(activity),
			"attachButton" to button, "fileButton" to button, "findCount" to TextView(activity),
			"findPrevious" to button, "findNext" to button,
			"sourceName" to "Matrix", "threadId" to room, "connector" to connector,
		).forEach { (name, value) -> field(name).set(activity, value) }
		activity.saveFile = ConnectorSaveFileState()
		activity.ioExecutor = Executor { work.add(it) }
		dir = File(activity.cacheDir, "${ConnectorConversationActivity.ATTACHMENTS_DIR_NAME}/largest")
			.apply { mkdirs() }
	}

	@After fun tearDown() {
		dir.deleteRecursively()
		clearFileProviderRoots()
	}

	// FileProvider caches roots statically, and each test gets a different cache dir.
	private fun clearFileProviderRoots() {
		val cache = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
		(cache.get(null) as MutableMap<*, *>).clear()
	}

	@Test fun sortsByCachedBytesWhenMetadataDiffersKeepsStableTiesAndTogglesBack() {
		openDialog(
			listOf(
				item("small.txt", 0, diskBytes = 10, metadataBytes = 9_000L),
				item("tie1.txt", 1, diskBytes = 40, metadataBytes = 5_000L),
				item("empty.txt", 2, diskBytes = 0, metadataBytes = 20_000L),
				item("big.txt", 3, diskBytes = 100, metadataBytes = null),
				item("tie2.txt", 4, diskBytes = 40, metadataBytes = 1L),
			),
		)
		assertFalse(largestFirst().isChecked)
		assertRows("tie2.txt", "big.txt", "empty.txt", "tie1.txt", "small.txt")

		toggleLargestFirst()
		assertTrue(largestFirst().isChecked)
		assertRows("big.txt", "tie2.txt", "tie1.txt", "small.txt", "empty.txt")
		assertSizes(100L, 40L, 40L, 10L, 0L)

		toggleLargestFirst()
		assertRows("tie2.txt", "big.txt", "empty.txt", "tie1.txt", "small.txt")
	}

	@Test fun removingFirstSortedItemKeepsLargestFirstAndOpensNextSortedItem() {
		val items = listOf(
			item("biggest.txt", 0, diskBytes = 120, metadataBytes = 8L),
			item("middle.txt", 1, diskBytes = 60, metadataBytes = 8L),
			item("smallest.txt", 2, diskBytes = 12, metadataBytes = 9_000L),
		)
		val middleUri = registerViewer(items[1].downloadedFile!!)
		openDialog(items)

		toggleLargestFirst()
		assertRows("biggest.txt", "middle.txt", "smallest.txt")

		click(0, 3)
		assertEquals(listOf(false, true, true), items.map { it.downloadedFile!!.exists() })
		assertTrue(largestFirst().isChecked)
		assertRows("middle.txt", "smallest.txt")
		val size = Formatter.formatFileSize(activity, 72L)
		assertEquals(
			activity.getString(R.string.connector_downloaded_total, 2, size),
			dialog().findViewById<TextView>(android.R.id.title)!!.text.toString(),
		)

		click(0, 0)
		assertNull(activity.activeDownloadedFilesDialog)
		val view = chooserTarget()
		assertEquals(Intent.ACTION_VIEW, view.action)
		assertEquals(middleUri, view.data)
	}

	@Test fun saveShareAndNameFilterStayAttachedToSortedItems() {
		val items = listOf(
			item("report-big.txt", 0, diskBytes = 200, metadataBytes = 5L),
			item("other-huge.txt", 1, diskBytes = 400, metadataBytes = 5L),
			item("report-small.txt", 2, diskBytes = 20, metadataBytes = 9_000L),
		)
		openDialog(items)
		toggleLargestFirst()
		assertRows("other-huge.txt", "report-big.txt", "report-small.txt")
		filter("report")
		assertRows("report-big.txt", "report-small.txt")

		click(0, 1)
		val picker = shadowOf(activity).nextStartedActivityForResult.intent
		assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
		assertEquals("report-big.txt", picker.getStringExtra(Intent.EXTRA_TITLE))

		shadowOf(activity).clearNextStartedActivities()
		openDialog(items)
		filter("report")
		assertRows("report-small.txt", "report-big.txt")
		toggleLargestFirst()
		assertRows("report-big.txt", "report-small.txt")

		click(0, 2)
		val send = chooserTarget()
		assertEquals(Intent.ACTION_SEND, send.action)
		val stream = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
		assertEquals(fileUri(items[0].downloadedFile!!), stream)
	}

	private fun chooserTarget(): Intent {
		val chooser = shadowOf(activity).nextStartedActivity
		assertEquals(Intent.ACTION_CHOOSER, chooser.action)
		return chooser.getParcelableExtra(Intent.EXTRA_INTENT)!!
	}

	private fun openDialog(items: List<ConnectorConversationMessageItem>) {
		field("messageState").set(activity, ConnectorConversationMessageListState(items))
		activity.showDownloadedFiles()
		idle()
	}

	private fun item(name: String, index: Int, diskBytes: Int, metadataBytes: Long?) =
		ConnectorConversationMessageItem(
			ConnectorSources.MATRIX, room, "\$m$index", 1_000L + index, false, name,
			ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(name, "text/plain", metadataBytes, "mxc://ex/$index"),
			downloadState = ConnectorDownloadState.DOWNLOADED,
			downloadedFile = File(dir, name).apply { writeBytes(ByteArray(diskBytes) { 97 }) },
		)

	private fun fileUri(file: File): Uri =
		FileProvider.getUriForFile(activity, "${activity.packageName}.connector.fileprovider", file)

	private fun registerViewer(file: File): Uri {
		val uri = fileUri(file)
		val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "text/plain")
			.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
		val viewer = ResolveInfo().apply {
			activityInfo = ActivityInfo().apply {
				packageName = "org.ex"
				name = "org.ex.View"
			}
		}
		shadowOf(activity.packageManager).addResolveInfoForIntent(intent, viewer)
		return uri
	}

	private fun dialog() = activity.activeDownloadedFilesDialog!!
	private fun largestFirst() = dialog().findViewById<CheckBox>(android.R.id.checkbox)!!
	private fun toggleLargestFirst() = largestFirst().performClick().also { idle() }
	private fun filter(query: String) =
		dialog().findViewById<EditText>(android.R.id.edit)!!.setText(query).also { idle() }
	private fun click(row: Int, target: Int) {
		(dialog().listView!!.getChildAt(row) as ViewGroup).getChildAt(target).performClick()
		idle()
		while (work.isNotEmpty()) work.removeAt(0).run()
		idle()
	}
	private fun idle() = shadowOf(Looper.getMainLooper()).idle()
	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }

	private fun assertSizes(vararg bytes: Long) {
		val adapter = dialog().listView!!.adapter
		val shown = (0 until adapter.count)
			.map { adapter.getItem(it).toString().split(" • ")[2] }
		assertEquals(bytes.map { Formatter.formatFileSize(activity, it) }, shown)
	}

	private fun assertRows(vararg names: String) {
		val adapter = dialog().listView!!.adapter
		val shown = (0 until adapter.count)
			.map { adapter.getItem(it).toString().substringBefore(".txt") + ".txt" }
		assertEquals(names.toList(), shown)
	}
}
