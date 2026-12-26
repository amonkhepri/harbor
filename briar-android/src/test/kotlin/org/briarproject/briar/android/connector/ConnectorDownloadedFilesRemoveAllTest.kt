package org.briarproject.briar.android.connector

import android.app.Application
import android.content.DialogInterface
import android.os.Looper
import android.widget.EditText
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorDownloadedFilesRemoveAllTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val room = "!room:example.org"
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
		connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		val button = android.widget.ImageButton(activity)
		mapOf(
			"list" to list, "composeBar" to list, "composeText" to EditText(activity),
			"attachButton" to button, "fileButton" to button, "findCount" to EditText(activity),
			"findPrevious" to button, "findNext" to button,
			"sourceName" to "Matrix", "threadId" to room, "connector" to connector,
		).forEach { (name, value) -> field(name).set(activity, value) }
		activity.saveFile = ConnectorSaveFileState()
		val base = ConnectorConversationActivity.ATTACHMENTS_DIR_NAME
		dir = File(activity.cacheDir, "$base/remove-all").apply { mkdirs() }
		val others = item("elsewhere.txt", 3, "!other:example.org")
		items = listOf("a.txt", "b.txt", "c.txt").mapIndexed { i, name -> item(name, i) } + others
		field("messageState").set(activity, ConnectorConversationMessageListState(items))
		activity.showDownloadedFiles()
		idle()
	}

	@After fun tearDown() = check(dir.deleteRecursively())

	@Test fun confirmRemovesEveryRoomDownloadEvenWhenFiltered() {
		dialog().findViewById<EditText>(android.R.id.edit)!!.setText("a.txt")
		val confirm = openConfirmation()
		val message = confirm.findViewById<android.widget.TextView>(android.R.id.message)!!
		assertEquals(
			activity.getString(R.string.connector_downloaded_remove_all_message, 3),
			"${message.text}",
		)
		click(confirm, DialogInterface.BUTTON_POSITIVE)
		assertNull(activity.activeDownloadedFilesDialog)
		assertFiles(false, false, false, true)
		assertEquals(1, ShadowToast.shownToastCount())
		assertEquals(
			activity.getString(R.string.connector_downloaded_remove_all_done),
			ShadowToast.getTextOfLatestToast(),
		)
	}

	@Test fun cancelRemovesNothing() {
		click(openConfirmation(), DialogInterface.BUTTON_NEGATIVE)
		assertNull(activity.activeDownloadedFilesDialog)
		assertFiles(true, true, true, true)
		assertEquals(0, ShadowToast.shownToastCount())
	}

	@Test fun backOnTheConfirmationReleasesIt() {
		openConfirmation().onBackPressed()
		idle()
		assertNull(activity.activeDownloadedFilesDialog)
		assertFiles(true, true, true, true)
	}

	@Test fun failuresAreCountedAndTheRestAreRemoved() {
		activity.deleteDownloadedFile = { it.name == "b.txt" && it.delete() }
		click(openConfirmation(), DialogInterface.BUTTON_POSITIVE)
		assertFiles(true, false, true, true)
		val state = field("messageState").get(activity) as ConnectorConversationMessageListState
		assertEquals(
			listOf(true, false, true, true),
			state.messages.map { it.downloadState == ConnectorDownloadState.DOWNLOADED },
		)
		assertEquals(1, ShadowToast.shownToastCount())
		val summary = activity.getString(R.string.connector_downloaded_remove_all_failed, 2)
		assertEquals(summary, ShadowToast.getTextOfLatestToast())
	}

	@Test fun sessionLossRemovesNothingAndAsksNothing() {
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
		assertFiles(true, true, true, true)
		assertEquals(0, ShadowToast.shownToastCount())
	}

	@Test fun sessionLossDuringTheFirstRemovalKeepsTheRestWithoutASummary() {
		disableSessionWhileDeleting("c.txt")
		assertFiles(true, true, false, true)
		assertEquals(0, ShadowToast.shownToastCount())
	}

	@Test fun sessionLossDuringTheLastRemovalShowsNoSummary() {
		disableSessionWhileDeleting("a.txt")
		assertFiles(false, false, false, true)
		assertEquals(0, ShadowToast.shownToastCount())
	}

	/** Removal runs newest first: c.txt, b.txt, a.txt. */
	private fun disableSessionWhileDeleting(name: String) {
		activity.deleteDownloadedFile = {
			if (it.name == name) Mockito.`when`(connector.isEnabled()).thenReturn(false)
			it.delete()
		}
		click(openConfirmation(), DialogInterface.BUTTON_POSITIVE)
	}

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

	private fun openConfirmation(): AlertDialog {
		val list = dialog()
		click(list, DialogInterface.BUTTON_NEUTRAL)
		assertTrue(dialog() !== list && dialog().isShowing)
		return dialog()
	}

	private fun click(dialog: AlertDialog, which: Int) {
		dialog.getButton(which).performClick()
		idle()
	}

	private fun assertFiles(vararg exists: Boolean) =
		assertEquals(exists.toList(), items.map { it.downloadedFile!!.exists() })

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
