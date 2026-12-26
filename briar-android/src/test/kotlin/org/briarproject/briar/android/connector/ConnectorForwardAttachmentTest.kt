package org.briarproject.briar.android.connector

import android.app.Application
import android.content.DialogInterface
import android.view.View
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Executor
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorImageSender
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorForwardAttachmentTest {

	@get:Rule
	val folder = TemporaryFolder()

	private val sourceRoomId = "!source:example.org"
	private val targetRoomId = "!target:example.org"
	private val bytes = byteArrayOf(1, 2, 3)
	private val connector = FakeConnector()
	private lateinit var activity: ConnectorConversationActivity

	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val root = FrameLayout(activity).apply { id = android.R.id.content }
		val list = BriarRecyclerView(activity)
		root.addView(list)
		setField("list", list)
		setField("threadId", sourceRoomId)
		setField("connector", connector)
		setField("textSender", connector)
		setField("fileSender", connector)
		setField("imageSender", connector)
		activity.ioExecutor = Executor { it.run() }
	}

	@Test
	fun fileIsForwardedWithItsNameAndType() {
		forward(item(ConnectorMessageType.FILE, "notes.pdf", "application/pdf"))

		assertEquals(listOf("file $targetRoomId notes.pdf application/pdf"), connector.sent)
		assertArrayEquals(bytes, connector.sentBytes)
	}

	@Test
	fun photoIsForwardedAsImage() {
		forward(item(ConnectorMessageType.PHOTO, "cat.png", "image/png"))

		assertEquals(listOf("image $targetRoomId cat.png image/png"), connector.sent)
		assertArrayEquals(bytes, connector.sentBytes)
	}

	@Test
	fun missingCacheFileSendsNothing() {
		val item = item(ConnectorMessageType.FILE, "notes.pdf", "application/pdf")
		item.downloadedFile!!.delete()
		forward(item)

		assertTrue(connector.sent.isEmpty())
		assertEquals(activity.getString(R.string.connector_forward_file_missing), failureText())
	}

	@Test
	fun oversizeFileSendsNothing() {
		val item = item(ConnectorMessageType.FILE, "big.bin", null)
		RandomAccessFile(item.downloadedFile!!, "rw").use {
			it.setLength(ConnectorFileSender.MAX_FILE_BYTES + 1L)
		}
		forward(item)

		assertTrue(connector.sent.isEmpty())
		assertEquals(activity.getString(R.string.connector_forward_file_too_large), failureText())
	}

	@Test
	fun pickerCancelSendsNothing() {
		activity.onForwardMessageClicked(item(ConnectorMessageType.FILE, "notes.pdf", null))
		ShadowLooper.idleMainLooper()
		dialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
		ShadowLooper.idleMainLooper()

		assertTrue(connector.sent.isEmpty())
		assertEquals(0, connector.prepared)
	}

	@Test
	fun failedSendCanBeRetried() {
		connector.succeed = false
		forward(item(ConnectorMessageType.FILE, "notes.pdf", "application/pdf"))
		assertEquals(activity.getString(R.string.connector_conversation_send_failed), failureText())

		connector.succeed = true
		retryButton().performClick()
		ShadowLooper.idleMainLooper()

		assertEquals(1, connector.sent.size)
		// The retry reuses the session captured at confirmation.
		assertEquals(1, connector.prepared)
	}

	@Test
	fun roomSwitchDuringSendOffersNoRetry() {
		connector.succeed = false
		var pending: Runnable? = null
		activity.ioExecutor = Executor { pending = it }
		val item = item(ConnectorMessageType.FILE, "notes.pdf", "application/pdf")
		activity.showForwardConfirm(item, connector, target())
		dialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		ShadowLooper.idleMainLooper()

		setField("threadId", "!other:example.org")
		pending!!.run()
		ShadowLooper.idleMainLooper()

		val action = snackbarView<TextView>(com.google.android.material.R.id.snackbar_action)
		assertTrue(action.visibility != View.VISIBLE || action.text.isEmpty())
	}

	/** Picks the target room and confirms. */
	private fun forward(item: ConnectorConversationMessageItem) {
		activity.onForwardMessageClicked(item)
		ShadowLooper.idleMainLooper()
		val list = dialog().findViewById<ListView>(android.R.id.list)!!
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		dialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		ShadowLooper.idleMainLooper()
	}

	private fun dialog(): AlertDialog = activity.getActiveForwardDialog()!!

	private fun <T : View> snackbarView(id: Int): T =
		activity.getForwardFailedSnackbar()!!.view.findViewById(id)

	private fun failureText() =
		snackbarView<TextView>(com.google.android.material.R.id.snackbar_text).text.toString()

	private fun retryButton() =
		snackbarView<TextView>(com.google.android.material.R.id.snackbar_action)

	private fun target() = ConnectorThread(
		ConnectorSources.MATRIX,
		targetRoomId,
		"Target",
		1000,
		"",
		false,
		ConnectorMessageType.TEXT,
	)

	private fun item(type: ConnectorMessageType, name: String, mime: String?) =
		ConnectorConversationMessageItem(
			ConnectorSources.MATRIX,
			sourceRoomId,
			"$1",
			1000L,
			false,
			name,
			type,
			attachment = ConnectorAttachmentMetadata(fileName = name, mimeType = mime),
			downloadState = ConnectorDownloadState.DOWNLOADED,
			downloadedFile = File(folder.root, name).apply { writeBytes(bytes) },
		)

	private fun setField(name: String, value: Any) {
		val field = ConnectorConversationActivity::class.java.getDeclaredField(name)
		field.isAccessible = true
		field.set(activity, value)
	}

	private inner class FakeConnector :
		ReadOnlyConnector,
		ConnectorTextSender,
		ConnectorFileSender,
		ConnectorImageSender {
		var succeed = true
		var prepared = 0
		val sent = mutableListOf<String>()
		var sentBytes: ByteArray? = null
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) = listOf(target())
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())

		override fun sendText(threadId: String, text: String) = false

		override fun prepareFileSend(threadId: String): ConnectorFileSender.PreparedFileSend {
			prepared++
			return ConnectorFileSender.PreparedFileSend { data, name, mime ->
				record("file $threadId $name $mime", data)
			}
		}

		override fun sendImage(
			threadId: String,
			imageBytes: ByteArray,
			fileName: String,
			mimeType: String,
		) = record("image $threadId $fileName $mimeType", imageBytes)

		private fun record(line: String, data: ByteArray): Boolean {
			if (!succeed) return false
			sent.add(line)
			sentBytes = data
			return true
		}
	}
}
