package org.briarproject.briar.android.connector

import android.app.Application
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.view.View
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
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
// Tall enough to lay out a second row with all of its stacked actions.
@Config(sdk = [21], application = Application::class, qualifiers = "h1000dp")
class ConnectorDownloadedFilesFilterTest {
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
		dir = File(activity.cacheDir, "$base/filter").apply { mkdirs() }
		// Listed newest first: notes.txt, Report-B.txt, photo.txt, report-a.txt.
		items = listOf("report-a.txt", "photo.txt", "Report-B.txt", "notes.txt")
			.mapIndexed { index, name -> item(name, index) }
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

	@Test fun filterNarrowsByNameReportsNoMatchesAndRestoresEveryRow() {
		val notice = dialog().findViewById<TextView>(android.R.id.empty)!!
		assertRows("notes.txt", "Report-B.txt", "photo.txt", "report-a.txt")
		filter(" REPORT ")
		assertRows("Report-B.txt", "report-a.txt")
		assertEquals(View.GONE, notice.visibility)
		filter("missing")
		assertRows()
		assertEquals(View.VISIBLE, notice.visibility)
		assertTrue(dialog().isShowing)
		filter("")
		assertEquals(View.GONE, notice.visibility)
		assertRows("notes.txt", "Report-B.txt", "photo.txt", "report-a.txt")
	}

	@Test fun openActsOnTheFilteredRow() {
		val uri = androidx.core.content.FileProvider.getUriForFile(
			activity,
			"${activity.packageName}.connector.fileprovider",
			items[0].downloadedFile!!,
		)
		val viewIntent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "text/plain")
			.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
		val viewer = ResolveInfo().apply {
			activityInfo = ActivityInfo().apply {
				packageName = "org.example.viewer"
				name = "org.example.viewer.OpenActivity"
			}
		}
		shadowOf(activity.packageManager).addResolveInfoForIntent(viewIntent, viewer)
		filter("report")
		row(1).getChildAt(0).performClick()
		runWork()
		val chooser = shadowOf(activity).nextStartedActivity
		val view = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(uri, view.data)
	}

	@Test fun saveCopyActsOnTheFilteredRow() {
		filter("report")
		button(1, 1).performClick()
		runWork()
		val picker = shadowOf(activity).nextStartedActivityForResult.intent
		assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
		assertEquals("report-a.txt", picker.getStringExtra(Intent.EXTRA_TITLE))
	}

	@Test fun removeWhileFilteredDeletesTheShownRowAndKeepsTheFilter() {
		filter("report")
		button(1, 3).performClick()
		runWork()
		assertEquals(listOf(false, true, true, true), items.map { it.downloadedFile!!.exists() })
		assertRows("Report-B.txt")

		button(0, 3).performClick()
		runWork()
		assertRows()
		assertTrue(dialog().isShowing)
		filter("")
		assertRows("notes.txt", "photo.txt")
	}

	@Test fun roomSwitchWhileFilteredActsOnNothing() {
		filter("report")
		val remove = button(0, 3)
		field("threadId").set(activity, "!other:example.org")
		show(emptyList())
		remove.performClick()
		runWork()
		assertNull(activity.activeDownloadedFilesDialog)
		assertNull(shadowOf(activity).nextStartedActivity)
		assertTrue(items.all { it.downloadedFile!!.exists() })
	}

	@Test fun removeAllCoversFilteredOutRowsButNoOtherRoom() {
		val other = item("elsewhere.txt", 4, "!other:example.org")
		show(items + other)
		filter("notes")
		val confirm = openConfirmation()
		val message = confirm.findViewById<TextView>(android.R.id.message)!!.text
		assertEquals(text(R.string.connector_downloaded_remove_all_message, 4), "$message")
		click(confirm, DialogInterface.BUTTON_POSITIVE)
		assertNull(activity.activeDownloadedFilesDialog)
		assertExists(false, false, false, false)
		assertTrue(other.downloadedFile!!.exists())
		assertSummary(text(R.string.connector_downloaded_remove_all_done))
	}

	@Test fun removeAllFailuresAreCountedAndTheRestAreRemoved() {
		activity.deleteDownloadedFile = { it.name == "photo.txt" && it.delete() }
		click(openConfirmation(), DialogInterface.BUTTON_POSITIVE)
		assertExists(true, false, true, true)
		val state = field("messageState").get(activity) as ConnectorConversationMessageListState
		assertEquals(
			listOf(true, false, true, true),
			state.messages.map { it.downloadState == ConnectorDownloadState.DOWNLOADED },
		)
		assertSummary(text(R.string.connector_downloaded_remove_all_failed, 3))
	}

	@Test fun cancelBackAndSessionLossRemoveNothing() {
		click(openConfirmation(), DialogInterface.BUTTON_NEGATIVE)
		assertNull(activity.activeDownloadedFilesDialog)
		activity.showDownloadedFiles()
		idle()
		openConfirmation().onBackPressed()
		idle()
		assertNull(activity.activeDownloadedFilesDialog)
		activity.showDownloadedFiles()
		idle()
		val confirm = openConfirmation()
		Mockito.`when`(connector.isEnabled()).thenReturn(false)
		click(confirm, DialogInterface.BUTTON_POSITIVE)
		assertNull(activity.activeDownloadedFilesDialog)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		activity.showDownloadedFiles()
		idle()
		Mockito.`when`(connector.isEnabled()).thenReturn(false)
		click(dialog(), DialogInterface.BUTTON_NEUTRAL)
		assertNull(activity.activeDownloadedFilesDialog)
		assertExists(true, true, true, true)
		assertEquals(0, ShadowToast.shownToastCount())
	}

	@Test fun titleTotalsTheFilesOnDiskAndFollowsRemoval() {
		items[1].downloadedFile!!.delete()
		items[3].downloadedFile!!.writeText("longer than the sender's size")
		activity.showDownloadedFiles()
		idle()
		assertTitle(3, 47L)
		button(0, 3).performClick()
		runWork()
		assertTitle(2, 18L)
	}

	@Test fun titleMeasuresASingleFileOfUnknownSize() {
		val unknown = ConnectorAttachmentMetadata("a.txt", "text/plain", null, "mxc://a/b")
		show(listOf(items[0].copy(attachment = unknown)))
		activity.showDownloadedFiles()
		idle()
		assertTitle(1, 9L)
	}

	private fun assertTitle(count: Int, bytes: Long) {
		val size = android.text.format.Formatter.formatFileSize(activity, bytes)
		val title = dialog().findViewById<TextView>(android.R.id.title)!!
		assertEquals(text(R.string.connector_downloaded_total, count, size), "${title.text}")
	}

	// Removal runs newest first, so these lose the session on the first and last file.
	@Test fun sessionLossDuringTheFirstRemovalKeepsTheRestWithoutASummary() =
		loseSessionWhileDeleting("notes.txt", true, true, true, false)

	@Test fun sessionLossDuringTheLastRemovalShowsNoSummary() =
		loseSessionWhileDeleting("report-a.txt", false, false, false, false)

	private fun loseSessionWhileDeleting(name: String, vararg exists: Boolean) {
		activity.deleteDownloadedFile = {
			if (it.name == name) Mockito.`when`(connector.isEnabled()).thenReturn(false)
			it.delete()
		}
		click(openConfirmation(), DialogInterface.BUTTON_POSITIVE)
		assertExists(*exists)
		assertEquals(0, ShadowToast.shownToastCount())
	}

	private fun openConfirmation(): AlertDialog {
		val list = dialog()
		click(list, DialogInterface.BUTTON_NEUTRAL)
		assertTrue(dialog() !== list && dialog().isShowing)
		return dialog()
	}

	private fun click(dialog: AlertDialog, which: Int) {
		dialog.getButton(which).performClick()
		runWork()
	}

	private fun assertExists(vararg exists: Boolean) =
		assertEquals(exists.toList(), items.map { it.downloadedFile!!.exists() })

	private fun assertSummary(summary: String) {
		assertEquals(1, ShadowToast.shownToastCount())
		assertEquals(summary, ShadowToast.getTextOfLatestToast())
	}

	private fun text(id: Int, vararg args: Any) = activity.getString(id, *args)

	private fun item(
		name: String,
		index: Int,
		thread: String = room,
	): ConnectorConversationMessageItem {
		val file = File(dir, name).apply { writeText("synthetic") }
		return ConnectorConversationMessageItem(
			ConnectorSources.MATRIX, thread, "\$m$index", 1_000L + index, false, name,
			ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				name,
				"text/plain",
				9L,
				"mxc://example.org/$index",
			),
			downloadState = ConnectorDownloadState.DOWNLOADED, downloadedFile = file,
		)
	}

	private fun dialog() = activity.activeDownloadedFilesDialog!!

	private fun filter(query: String) {
		dialog().findViewById<EditText>(android.R.id.edit)!!.setText(query)
		idle()
	}

	private fun row(index: Int) = dialog().listView!!.getChildAt(index) as ViewGroup

	private fun button(row: Int, target: Int) = row(row).getChildAt(target) as Button

	private fun assertRows(vararg names: String) {
		val adapter = dialog().listView!!.adapter
		val shown = (0 until adapter.count)
			.map { adapter.getItem(it).toString().substringBefore(".txt") + ".txt" }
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
