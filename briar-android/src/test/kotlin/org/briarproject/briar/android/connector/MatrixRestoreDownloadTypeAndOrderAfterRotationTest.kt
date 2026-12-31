package org.briarproject.briar.android.connector

import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioButton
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixRestoreDownloadTypeAndOrderAfterRotationTest {
	private val room = "!room:example.org"

	// Listed newest first, so largest first reorders the two images.
	private val files = listOf(
		Triple("large.png", "image/png", 30),
		Triple("notes.txt", "text/plain", 20),
		Triple("small.png", "image/png", 10),
	)
	private lateinit var controller: ActivityController<ConnectorConversationActivity>
	private val activity get() = controller.get()

	@After fun tearDown() {
		controller.pause().stop().destroy()
	}

	@Test fun rotationKeepsTypeAndLargestFirst() {
		openList()
		assertNames("small.png", "notes.txt", "large.png")
		kindButton(R.string.matrix_downloaded_kind_images).performClick()
		largestFirst().performClick()
		assertNames("large.png", "small.png")
		repeat(2) {
			controller.recreate()
			assertTrue(kindButton(R.string.matrix_downloaded_kind_images).isChecked)
			assertTrue(largestFirst().isChecked)
			assertNames("large.png", "small.png")
		}
		kindButton(R.string.matrix_downloaded_kind_other).performClick()
		largestFirst().performClick()
		controller.recreate()
		assertTrue(kindButton(R.string.matrix_downloaded_kind_other).isChecked)
		assertFalse(largestFirst().isChecked)
		assertNames("notes.txt")
	}

	@Test fun queryIsRestoredTogetherWithTypeAndOrder() {
		openList()
		kindButton(R.string.matrix_downloaded_kind_images).performClick()
		largestFirst().performClick()
		header<EditText>(android.R.id.edit).setText("small")
		controller.recreate()
		assertEquals("small", header<EditText>(android.R.id.edit).text.toString())
		assertTrue(largestFirst().isChecked)
		assertNames("small.png")
	}

	@Test fun anotherRoomGetsNoRestoredChoices() {
		openList()
		kindButton(R.string.matrix_downloaded_kind_images).performClick()
		largestFirst().performClick()
		activity.intent.putExtra(ConnectorConversationActivity.THREAD_ID, "!other:example.org")
		controller.recreate()
		assertNull(activity.activeDownloadedFilesDialog)
	}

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
		activity.showDownloadedFiles()
	}

	private fun <T : View> header(id: Int): T =
		activity.activeDownloadedFilesDialog!!.findViewById<T>(id)!!

	private fun largestFirst() = header<CheckBox>(android.R.id.checkbox)

	private fun kindButton(label: Int): RadioButton {
		val text = activity.getString(label)
		fun find(view: View): RadioButton? = when (view) {
			is RadioButton -> view.takeIf { it.text.toString() == text }
			is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { find(view.getChildAt(it)) }
			else -> null
		}
		return find(activity.activeDownloadedFilesDialog!!.window!!.decorView)!!
	}

	private fun assertNames(vararg names: String) {
		val adapter = activity.activeDownloadedFilesDialog!!.listView.adapter
		val shown = (0 until adapter.count).map { row ->
			val label = adapter.getItem(row).toString()
			files.single { label.contains(it.first) }.first
		}
		assertEquals(names.toList(), shown)
	}

	private inner class FakeConnector : ReadOnlyConnector, ConnectorFileDownloader {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int): List<Nothing> = emptyList()

		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(
				files.mapIndexed { index, (name, mimeType, size) ->
					ConnectorMessage(
						ConnectorSources.MATRIX, room, "\$$name", index + 1, false, name, index + 1L,
						ConnectorMessageType.FILE,
						attachment = ConnectorAttachmentMetadata(
							name, mimeType, size.toLong(), "mxc://a/$index",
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
			val (name, _, size) = files.single { "\$${it.first}" == messageId }
			val file = File(destinationDir, name).apply { writeBytes(ByteArray(size)) }
			return ConnectorFileDownloader.DownloadResult.Success(file)
		}
	}
}
