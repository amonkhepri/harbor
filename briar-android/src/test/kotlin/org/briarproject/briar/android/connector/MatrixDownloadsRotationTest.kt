package org.briarproject.briar.android.connector

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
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
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.withSettings
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixDownloadsRotationTest {
	private val room = "!room:example.org"
	private var result: () -> ConnectorMessageReadResult = ::loaded
	private lateinit var file: File
	private lateinit var controller: ActivityController<ConnectorConversationActivity>
	private val activity get() = controller.get()

	@After fun tearDown() {
		controller.pause().stop().destroy()
		assertFalse(file.exists())
	}

	@Test fun rotationReopensTheFilteredListWithItsFiles() {
		openListFilteredBy("rep")
		repeat(2) {
			rotate()
			assertEquals("rep", dialog()!!.findViewById<EditText>(android.R.id.edit)!!.text.toString())
			assertEquals(2, dialog()!!.listView.adapter.count) // One per page.
			assertTrue(file.exists())
		}
	}

	@Test fun removeAllConfirmationIsNotRestored() {
		openListFilteredBy("")
		dialog()!!.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
		idle()
		rotate()
		assertNull(dialog())
		assertTrue(file.exists())
		activity.showDownloadedFiles()
		File(activity.cacheDir, "matrix_attachments").deleteRecursively()
		rotate()
		assertNull(dialog())
	}

	@Test fun endedSessionLeavesTheListClosedAndDeletesTheFiles() {
		openListFilteredBy("rep")
		result = { ConnectorMessageReadResult.SessionExpired }
		rotate()
		assertNull(dialog())
		assertFalse(file.exists())
		result = ::loaded
		reload()
		assertEquals(1, messageCount()) // The earlier page does not come back.
	}

	@Test fun emptyLoadRestoresNothingUntilMessagesReturn() {
		openListFilteredBy("rep")
		result = { ConnectorMessageReadResult.Success(emptyList()) }
		rotate()
		assertNull(dialog())
		assertEquals(0, messageCount())
		rotate()
		result = ::loaded
		reload()
		assertEquals(2, dialog()!!.listView.adapter.count)
	}

	@Test fun savedStateOfAnotherRoomIsIgnored() {
		openListFilteredBy("rep")
		val saved = Bundle()
		controller.saveInstanceState(saved).pause().stop().destroy()
		result = { ConnectorMessageReadResult.LoadFailed }
		val intent = activity.intent.putExtra(
			ConnectorConversationActivity.THREAD_ID,
			"!other:example.org",
		)
		controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		activity.setTheme(R.style.BriarTheme)
		controller.setup(saved)
		idle()
		val next = Bundle().also { controller.saveInstanceState(it) }
		assertFalse(next.containsKey("downloadsRoom"))
		assertNull(dialog())
	}

	private fun openListFilteredBy(query: String) {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorOlderMessageLoader::class.java),
		)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		`when`(connector.getRecentMessageReadResult(anyString(), anyInt())).thenAnswer { result() }
		`when`((connector as ConnectorOlderMessageLoader).loadOlderMessages(room, "\$file", 50))
			.thenReturn(ConnectorOlderMessageReadResult.Success(listOf(message("\$old", 1)), true))
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, room)
		controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		activity.setTheme(R.style.BriarTheme)
		controller.setup()
		idle()
		shadowOf(activity).clickMenuItem(R.id.action_load_earlier_connector_conversation)
		idle()
		download()
		activity.showDownloadedFiles()
		dialog()!!.findViewById<EditText>(android.R.id.edit)!!.setText(query)
	}

	private fun download() {
		var state = field("messageState").get(activity) as ConnectorConversationMessageListState

		@Suppress("UNCHECKED_CAST")
		val dirs = field("downloadDirs").get(activity) as MutableMap<String, File>
		for ((index, message) in state.messages.withIndex().reversed()) {
			val dir = File(activity.cacheDir, "matrix_attachments/rotation$index").apply { mkdirs() }
			file = File(dir, "report.txt").apply { writeText("synthetic") }
			ConnectorConversationActivity.retainCaptureDir(dir)
			activity.ownedDownloadDirs.add(dir)
			dirs[message.stableId] = dir
			state = state.updateDownloadState(message.stableId, ConnectorDownloadState.DOWNLOADED, file)
		}
		field("messageState").set(activity, state)
	}

	private fun loaded(): ConnectorMessageReadResult =
		ConnectorMessageReadResult.Success(listOf(message("\$file", 1_000)))

	private fun message(id: String, date: Int) = ConnectorMessage(
		ConnectorSources.MATRIX, room, id, date, false, "report.txt", date.toLong(),
		ConnectorMessageType.FILE,
		attachment = ConnectorAttachmentMetadata("report.txt", "text/plain", 9L, "mxc://a/$date"),
	)

	private fun rotate() = controller.recreate().also { idle() }

	private fun reload() {
		activity.markBackgrounded()
		activity.reloadOnResume()
		idle()
	}

	private fun messageCount() =
		(field("messageState").get(activity) as ConnectorConversationMessageListState).messages.size

	private fun dialog() = activity.activeDownloadedFilesDialog

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
