package org.briarproject.briar.android.connector

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.net.Uri
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.content.FileProvider
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixPasteDocumentTest {
	@get:Rule val rule = InstantTaskExecutorRule()

	private val harness = AttachmentConfirmHarness()
	private val matrix = SyntheticMatrixConnector(harness.connector)
	private val app =
		RuntimeEnvironment.getApplication() as ConnectorConversationActivityTest.LifecycleApplication
	private val document = Uri.parse("content://picker/document/1")

	init {
		ConnectorDraftStore.clearAll()
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(matrix))
	}

	@After fun reset() = ConnectorDraftStore.clearAll()

	@Test fun pastedPdfAndUnknownTypesAreSentOnlyAfterConfirmation() = with(harness) {
		for (type in listOf("application/pdf", null)) {
			`when`(provider.getType(document)).thenReturn(type)
			matrix.sentTypes.clear()
			val activity = open()
			serve(activity, byteArrayOf(1, 2, 3))
			compose(activity).setText("draft")

			paste(activity, clip(document))

			assertNotNull(dialog(activity))
			assertEquals(emptyList<String>(), matrix.sentTypes)
			click(activity, DialogInterface.BUTTON_POSITIVE)
			assertEquals(listOf(type ?: "application/octet-stream"), matrix.sentTypes)
			assertEquals("draft", compose(activity).text.toString())
			activity.pause().stop().destroy()
			ConnectorDraftStore.clearAll()
		}
	}

	@Test fun cancelledPasteSendsNothingAndFreesTheComposer() = with(harness) {
		val activity = open()

		paste(activity, clip(file))
		click(activity, DialogInterface.BUTTON_NEGATIVE)

		assertNull(dialog(activity))
		assertEquals(true, compose(activity).isEnabled)
		assertEquals("", compose(activity).text.toString())
		assertEquals(emptyList<String>(), matrix.sentTypes)
	}

	@Test fun oversizeDocumentOfUnknownSizeIsNotSent() = with(harness) {
		val activity = open()
		serve(activity, ByteArray(ConnectorFileSender.MAX_FILE_BYTES + 1))

		paste(activity, clip(document))
		click(activity, DialogInterface.BUTTON_POSITIVE)

		assertEquals(emptyList<String>(), matrix.sentTypes)
	}

	@Test fun ownProviderTextAndMultipleItemsAreNotOffered() = with(harness) {
		FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
			.let { (it.get(null) as MutableMap<*, *>).clear() }
		val own = Uri.parse(
			"content://${app.packageName}.connector.fileprovider/matrix_attachments/a/b.pdf",
		)
		val activity = open()
		val multiple = clip(document).apply { addItem(ClipData.Item(file)) }
		val labelled = ClipData(
			ClipDescription("link", arrayOf("text/plain")),
			ClipData.Item("Example", null, document),
		)

		for (ignored in listOf(clip(own), multiple, ClipData.newPlainText("t", "hello"), labelled)) {
			paste(activity, ignored)
			assertNull(dialog(activity))
		}
		assertEquals(emptyList<String>(), matrix.sentTypes)
	}

	private fun clip(uri: Uri) =
		ClipData(ClipDescription("doc", arrayOf("application/pdf")), ClipData.Item(uri))

	private fun serve(on: ActivityController<ConnectorConversationActivity>, bytes: ByteArray) =
		shadowOf(on.get().contentResolver).registerInputStream(document, bytes.inputStream())

	private fun compose(on: ActivityController<ConnectorConversationActivity>) =
		on.get().findViewById<ConnectorComposeText>(R.id.connectorConversationComposeText)

	private fun paste(on: ActivityController<ConnectorConversationActivity>, clip: ClipData) {
		val clipboard = on.get().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(clip)
		compose(on).onTextContextMenuItem(android.R.id.paste)
		ShadowLooper.idleMainLooper()
	}

	/** The media connector plus text sending, which makes the composer visible. */
	internal class SyntheticMatrixConnector(
		private val base: AttachmentConfirmHarness.MediaConnector,
	) : ReadOnlyConnector by base,
		org.briarproject.briar.api.connector.ConnectorImageSender by base,
		ConnectorFileSender,
		ConnectorTextSender {
		val sentTypes = mutableListOf<String>()
		override fun sendText(threadId: String, text: String) = true
		override fun prepareFileSend(threadId: String) =
			ConnectorFileSender.PreparedFileSend { _, _, type -> sentTypes.add(type) }
	}
}
