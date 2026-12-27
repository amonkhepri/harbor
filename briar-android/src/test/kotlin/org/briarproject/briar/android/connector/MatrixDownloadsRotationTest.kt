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
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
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
			assertEquals("rep", filterField()!!.text.toString())
			assertEquals(1, dialog()!!.listView.adapter.count)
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
		file.delete()
		rotate()
		assertNull(dialog())
	}

	@Test fun endedSessionLeavesTheListClosedAndDeletesTheFiles() {
		openListFilteredBy("rep")
		result = { ConnectorMessageReadResult.SessionExpired }
		rotate()
		assertNull(dialog())
		assertFalse(file.exists())
	}

	@Test fun savedStateOfAnotherRoomIsIgnored() {
		openListFilteredBy("rep")
		val saved = Bundle()
		controller.saveInstanceState(saved).pause().stop().destroy()
		result = { ConnectorMessageReadResult.LoadFailed }
		val intent = Intent(activity.intent)
			.putExtra(ConnectorConversationActivity.THREAD_ID, "!other:example.org")
		controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		activity.setTheme(R.style.BriarTheme)
		controller.setup(saved)
		idle()
		val next = Bundle()
		controller.saveInstanceState(next)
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
			withSettings().extraInterfaces(ConnectorFileDownloader::class.java),
		)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		`when`(connector.getRecentMessageReadResult(room, 50)).thenAnswer { result() }
		`when`(connector.getRecentMessageReadResult("!other:example.org", 50))
			.thenAnswer { result() }
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, room)
		controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		activity.setTheme(R.style.BriarTheme)
		controller.setup()
		idle()
		download()
		activity.showDownloadedFiles()
		idle()
		filterField()!!.setText(query)
	}

	private fun download() {
		val dir = File(activity.cacheDir, "matrix_attachments/rotation").apply { mkdirs() }
		file = File(dir, "report.txt").apply { writeText("synthetic") }
		ConnectorConversationActivity.retainCaptureDir(dir)
		activity.ownedDownloadDirs.add(dir)
		val state = field("messageState").get(activity) as ConnectorConversationMessageListState
		val id = state.messages.single().stableId
		@Suppress("UNCHECKED_CAST")
		(field("downloadDirs").get(activity) as MutableMap<String, File>)[id] = dir
		field("messageState").set(
			activity,
			state.updateDownloadState(id, ConnectorDownloadState.DOWNLOADED, file),
		)
	}

	private fun loaded(): ConnectorMessageReadResult = ConnectorMessageReadResult.Success(
		listOf(
			ConnectorMessage(
				ConnectorSources.MATRIX, room, "\$file", 1_000, false, "report.txt", 1L,
				ConnectorMessageType.FILE,
				attachment = ConnectorAttachmentMetadata("report.txt", "text/plain", 9L, "mxc://a/1"),
			),
		),
	)

	private fun rotate() {
		controller.recreate()
		idle()
	}

	private fun dialog() = activity.activeDownloadedFilesDialog

	private fun filterField() = dialog()?.findViewById<EditText>(android.R.id.edit)

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
