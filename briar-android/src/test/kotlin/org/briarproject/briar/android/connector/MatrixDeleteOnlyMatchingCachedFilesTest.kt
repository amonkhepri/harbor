package org.briarproject.briar.android.connector

import android.content.DialogInterface
import android.content.Intent
import android.view.View
import android.widget.EditText
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorFileDownloader
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixDeleteOnlyMatchingCachedFilesTest {
	private val room = "!room:example.org"
	private val names = listOf("cat-1.png", "cat-2.png", "notes.txt")
	private lateinit var controller: ActivityController<ConnectorConversationActivity>
	private val activity get() = controller.get()

	@After fun tearDown() {
		controller.pause().stop().destroy()
	}

	@Test fun removesShownRowsOnlyAfterConfirmation() {
		openList()
		filter("")
		assertEquals(View.GONE, removeShown().visibility)
		activity.activeDownloadedFilesDialog!!.dismiss()
		filter("cat")
		val files = cached()
		removeShown().performClick()
		assertEquals(files, cached())
		confirm()
		assertEquals(setOf("notes.txt"), cached())
		assertToast(activity.getString(R.string.matrix_downloaded_remove_shown_done))
	}

	@Test fun noRemovalIsOfferedWhenNothingMatches() {
		openList()
		filter("absent")
		assertEquals(View.GONE, removeShown().visibility)
	}

	@Test fun keepsAFileThatAHiddenRowShares() {
		openList()
		share("cat-1.png", "notes.txt")
		filter("cat")
		removeShown().performClick()
		confirm()
		assertEquals(setOf("cat-1.png", "notes.txt"), cached())
		assertEquals(file("notes.txt"), file("cat-1.png"))
		assertToast(activity.getString(R.string.matrix_downloaded_remove_shown_kept, 1))
	}

	@Test fun reportsPartialFailure() {
		openList()
		activity.deleteDownloadedFile = { it.name != "cat-1.png" && it.delete() }
		filter("cat")
		removeShown().performClick()
		confirm()
		assertEquals(setOf("cat-1.png", "notes.txt"), cached())
		assertToast(activity.getString(R.string.matrix_downloaded_remove_shown_failed, 1))
	}

	@Test fun staleRoomAbortsTheConfirmedRemoval() {
		openList()
		filter("cat")
		removeShown().performClick()
		val files = names.map { file(it)!! }
		ConnectorConversationActivity::class.java.getDeclaredField("threadId").apply {
			isAccessible = true
			set(activity, "!other:example.org")
		}
		confirm()
		assertEquals(files, files.filter { it.isFile })
	}

	private fun item(name: String) =
		activity.messageState.messages.single { it.connectorMessageId == "\$$name" }

	private fun file(name: String) = item(name).downloadedFile

	private fun cached() = names.filter { file(it)?.isFile == true }.toSet()

	/** Points [name] at the cached file of [other], as two rows with one cache key would. */
	private fun share(name: String, other: String) = run {
		activity.messageState =
			activity.messageState.updateDownloadState(
				item(name).stableId,
				ConnectorDownloadState.DOWNLOADED,
				file(other),
			)
	}

	private fun filter(query: String) {
		activity.showDownloadedFiles()
		activity.activeDownloadedFilesDialog!!.findViewById<EditText>(android.R.id.edit)!!
			.setText(query)
	}

	private fun removeShown(): View =
		activity.activeDownloadedFilesDialog!!.findViewById(android.R.id.button2)!!

	private fun confirm() {
		activity.activeDownloadedFilesDialog!!.getButton(DialogInterface.BUTTON_POSITIVE)
			.performClick()
		ShadowLooper.idleMainLooper()
	}

	private fun assertToast(text: String) = assertEquals(text, ShadowToast.getTextOfLatestToast())

	private fun openList() {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.ioExecutor()).thenReturn(Executor(Runnable::run))
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(FakeConnector()))
		val intent = Intent(app, ConnectorConversationActivity::class.java)
			.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
			.putExtra(ConnectorConversationActivity.THREAD_ID, room)
		controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		controller.setup()
		activity.messageState.messages.reversed().forEach { activity.onFileClicked(it) }
	}

	private inner class FakeConnector :
		ReadOnlyConnector,
		ConnectorFileDownloader {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int): List<Nothing> = emptyList()

		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(
				names.mapIndexed { index, name ->
					ConnectorMessage(
						ConnectorSources.MATRIX, room, "\$$name", index + 1, false, name, index + 1L,
						ConnectorMessageType.FILE,
						attachment = ConnectorAttachmentMetadata(
							name,
							"application/octet-stream",
							4L,
							"mxc://a/$index",
						),
					)
				},
			)

		override fun downloadFile(
			threadId: String,
			messageId: String,
			attachment: ConnectorAttachmentMetadata,
			destinationDir: File,
			isCancelled: () -> Boolean,
		): ConnectorFileDownloader.DownloadResult {
			val name = names.single { "\$$it" == messageId }
			val file = File(destinationDir, name).apply { writeBytes(ByteArray(4)) }
			return ConnectorFileDownloader.DownloadResult.Success(file)
		}
	}
}
