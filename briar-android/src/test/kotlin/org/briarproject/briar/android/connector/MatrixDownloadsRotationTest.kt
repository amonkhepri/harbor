package org.briarproject.briar.android.connector

import android.content.Intent
import android.os.Bundle
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorOlderMessageLoader
import org.briarproject.briar.api.connector.ConnectorOlderMessageReadResult
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper.idleMainLooper
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixDownloadsRotationTest {
	private val room = "!room:example.org"
	private var result: () -> ConnectorMessageReadResult = { loaded() }
	private lateinit var file: File
	private var io: (Runnable) -> Unit = Runnable::run
	private lateinit var controller: ActivityController<ConnectorConversationActivity>
	private val activity get() = controller.get()

	@After fun tearDown() {
		controller.pause().stop().destroy()
		assertFalse(file.exists())
	}

	@Test fun rotationReopensTheFilteredListWithItsFiles() {
		openListFilteredBy("rep")
		repeat(2) {
			controller.recreate()
			assertEquals("rep", dialog()!!.findViewById<EditText>(android.R.id.edit)!!.text.toString())
			assertEquals(2, dialog()!!.listView.adapter.count) // One per page.
		}
		dialog()!!.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
		idleMainLooper()
		controller.recreate()
		assertNull(dialog())
		assertTrue(file.exists())
		activity.showDownloadedFiles()
		File(activity.cacheDir, "matrix_attachments").deleteRecursively()
		controller.recreate()
		assertNull(dialog())
	}

	@Test fun onlyALiveRoomWithMessagesRestores() {
		openListFilteredBy("rep")
		result = { ConnectorMessageReadResult.Success(emptyList()) }
		controller.recreate()
		assertNull(dialog())
		assertEquals(0, activity.messageState.messages.size)
		controller.recreate()
		result = { loaded() }
		reload()
		assertEquals(2, dialog()!!.listView.adapter.count)
		result = { loaded("\$new", 2_000) }
		refresh()
		val held = mutableListOf<Runnable>()
		io = { held += it }
		activity.onFileClicked(activity.messageState.messages.last())
		shadowOf(activity).clickMenuItem(R.id.action_load_earlier_connector_conversation)
		io = Runnable::run
		val saved = file
		activity.saveFile.beginPick("\$old", saved, saved.parentFile) // A Save copy is pending.
		result = { ConnectorMessageReadResult.SessionExpired }
		refresh() // Expires before the next recreation.
		held.forEach { it.run() } // Both requests complete after the session ended.
		idleMainLooper()
		assertFalse(file.exists())
		assertNull(dialog())
		assertTrue(activity.messageState.messages.all { it.downloadedFile == null })
		assertTrue(saved.exists())
		activity.saveFile.beginCopy(false) // Cancelling releases the source.
		assertFalse(saved.exists())
		result = { loaded() }
		reload()
		assertEquals(1, activity.messageState.messages.size)
		controller.recreate()
		assertEquals(1, activity.messageState.messages.size) // The earlier page does not come back.
	}

	@Test fun downloadThatLeavesTheRecentWindowSurvivesRotation() {
		openListFilteredBy("rep", loadEarlier = false)
		result = { loaded("\$new", 2_000) }
		controller.recreate()
		assertEquals(1, dialog()!!.listView.adapter.count)
		assertEquals(2, activity.messageState.messages.size)
		result = { ConnectorMessageReadResult.SessionExpired }
		controller.recreate() // Expires while the rows are still waiting to be restored.
		assertFalse(file.exists())
	}

	@Test fun savedStateOfAnotherRoomIsIgnored() {
		openListFilteredBy("rep")
		activity.intent.putExtra(ConnectorConversationActivity.THREAD_ID, "!other:example.org")
		result = { ConnectorMessageReadResult.LoadFailed }
		controller.recreate()
		val next = Bundle().also { controller.saveInstanceState(it) }
		assertFalse(next.containsKey("downloadsRoom"))
	}

	private fun openListFilteredBy(query: String, loadEarlier: Boolean = true) {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.ioExecutor()).thenReturn(Executor { io(it) })
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(FakeConnector()))
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, room)
		controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		controller.setup()
		if (loadEarlier) shadowOf(activity).clickMenuItem(R.id.action_load_earlier_connector_conversation)
		activity.messageState.messages.reversed().forEach { activity.onFileClicked(it) }
		activity.showDownloadedFiles()
		dialog()!!.findViewById<EditText>(android.R.id.edit)!!.setText(query)
	}

	private inner class FakeConnector :
		ReadOnlyConnector,
		ConnectorOlderMessageLoader,
		ConnectorFileDownloader {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int): List<Nothing> = emptyList()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) = result()
		override fun loadOlderMessages(threadId: String, beforeMessageId: String, limit: Int) =
			ConnectorOlderMessageReadResult.Success(listOf(message("\$old", 1)), false)

		override fun downloadFile(
			threadId: String,
			messageId: String,
			attachment: ConnectorAttachmentMetadata,
			destinationDir: File,
			isCancelled: () -> Boolean,
		): ConnectorFileDownloader.DownloadResult {
			file = File(destinationDir, "report.txt").apply { writeText("synthetic") }
			return ConnectorFileDownloader.DownloadResult.Success(file)
		}
	}

	private fun loaded(id: String = "\$file", date: Int = 1_000): ConnectorMessageReadResult =
		ConnectorMessageReadResult.Success(listOf(message(id, date)))

	private fun message(id: String, date: Int) = ConnectorMessage(
		ConnectorSources.MATRIX, room, id, date, false, "report.txt", date.toLong(),
		ConnectorMessageType.FILE,
		attachment = ConnectorAttachmentMetadata("report.txt", "text/plain", 9L, "mxc://a/$date"),
	)

	private fun reload() = controller.pause().stop().restart().start().resume().also {
		idleMainLooper()
	}

	private fun refresh() {
		shadowOf(activity).clickMenuItem(R.id.action_refresh_connector_conversation)
		idleMainLooper()
	}

	private fun dialog() = activity.activeDownloadedFilesDialog
}
