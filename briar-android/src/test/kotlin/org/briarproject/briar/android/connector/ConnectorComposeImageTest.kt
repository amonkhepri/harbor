package org.briarproject.briar.android.connector

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.net.Uri
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.view.ContentInfoCompat
import androidx.core.view.ViewCompat
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorImageSender
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class ConnectorComposeImageTest {
	@get:Rule val rule = InstantTaskExecutorRule()

	private val harness = AttachmentConfirmHarness()
	private val videoUri = Uri.parse("content://picker/video/1")
	private val matrix = SyntheticMatrixConnector(harness.connector)
	private val app =
		RuntimeEnvironment.getApplication() as ConnectorConversationActivityTest.LifecycleApplication

	init {
		ConnectorDraftStore.clearAll()
		`when`(harness.provider.getType(videoUri)).thenReturn("video/mp4")
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(matrix))
	}

	@After fun resetDrafts() {
		ConnectorDraftStore.clearAll()
	}

	@Test fun clipboardImagePasteRoutesThroughSendConfirmation() = with(harness) {
		val activity = openReady()
		paste(activity, ClipData.newUri(activity.get().contentResolver, "img", image))
		assertNotNull(dialog(activity))
		assertEquals("", compose(activity).text.toString())
		assertTrue(matrix.sentImages.isEmpty())
		click(activity, DialogInterface.BUTTON_POSITIVE)
		assertNull(dialog(activity))
		assertEquals(listOf(roomId to "image/png"), matrix.sentImages)
	}

	@Test fun keyboardImageInsertionAdvertisesMimeAndRequiresConfirmation() = with(harness) {
		val activity = openReady()
		val editorInfo = EditorInfo()
		val ic = compose(activity).onCreateInputConnection(editorInfo)!!
		assertArrayEquals(arrayOf("image/*"), EditorInfoCompat.getContentMimeTypes(editorInfo))
		assertTrue(commitImage(ic, editorInfo, image, "image/png"))
		assertNotNull(dialog(activity))
		assertEquals("", compose(activity).text.toString())
		assertTrue(matrix.sentImages.isEmpty())
		click(activity, DialogInterface.BUTTON_NEGATIVE)
		assertNull(dialog(activity))
		assertTrue(matrix.sentImages.isEmpty())
	}

	@Test fun unsupportedTypesAndNonContentUrisAreRejected() = with(harness) {
		val activity = openReady()
		val editorInfo = EditorInfo()
		val ic = compose(activity).onCreateInputConnection(editorInfo)!!
		assertFalse(commitImage(ic, editorInfo, videoUri, "video/mp4"))
		assertFalse(commitImage(ic, editorInfo, file, "image/png"))
		paste(activity, ClipData.newUri(activity.get().contentResolver, "doc", file))
		for (badUri in listOf(Uri.parse("file:///tmp/a.png"), Uri.parse("https://example.com/a.png"))) {
			val clip = ClipData(ClipDescription("img", arrayOf("image/png")), ClipData.Item(badUri))
			paste(activity, clip)
			val payload =
				ContentInfoCompat.Builder(clip, ContentInfoCompat.SOURCE_INPUT_METHOD).build()
			assertNotNull(ViewCompat.performReceiveContent(compose(activity), payload))
		}
		assertNull(dialog(activity))
		assertEquals("", compose(activity).text.toString())
		assertTrue(matrix.sentImages.isEmpty())
	}

	@Test fun sendInFlightRejectsPastedAndKeyboardImages() = with(harness) {
		val queued = ArrayDeque<Runnable>()
		`when`(app.component.ioExecutor()).thenReturn(Executor { queued.add(it) })
		val activity = openReady()
		while (queued.isNotEmpty()) queued.removeFirst().run()
		ShadowLooper.idleMainLooper()
		val editorInfo = EditorInfo()
		val ic = compose(activity).onCreateInputConnection(editorInfo)!!
		compose(activity).setText("hello")
		activity.get().findViewById<View>(R.id.connectorConversationSendButton).performClick()
		assertFalse(commitImage(ic, editorInfo, image, "image/png"))
		paste(activity, ClipData.newUri(activity.get().contentResolver, "img", image))
		assertNull(dialog(activity))
		assertTrue(matrix.sentImages.isEmpty())
	}

	@Test fun roomSwitchDiscardsPendingImageAndTargetsNewRoom() = with(harness) {
		val activity = openReady()
		paste(activity, ClipData.newUri(activity.get().contentResolver, "img", image))
		assertNotNull(dialog(activity))
		activity.newIntent(intent("!other:example.org"))
		ShadowLooper.idleMainLooper()
		assertNull(dialog(activity))
		assertTrue(matrix.sentImages.isEmpty())
		paste(activity, ClipData.newUri(activity.get().contentResolver, "img", image))
		click(activity, DialogInterface.BUTTON_POSITIVE)
		assertEquals(listOf("!other:example.org" to "image/png"), matrix.sentImages)
	}

	@Test fun plainTextPasteStillInsertsTextWithoutConfirmation() = with(harness) {
		val activity = openReady()
		paste(activity, ClipData.newPlainText("text", "hello matrix"))
		assertNull(dialog(activity))
		assertEquals("hello matrix", compose(activity).text.toString())
		assertTrue(matrix.sentImages.isEmpty())
	}

	private fun openReady() = harness.open().also {
		shadowOf(it.get().contentResolver)
			.registerInputStream(harness.image, byteArrayOf(1, 2, 3).inputStream())
	}

	private fun compose(on: ActivityController<ConnectorConversationActivity>) =
		on.get().findViewById<ConnectorComposeText>(R.id.connectorConversationComposeText)

	private fun paste(on: ActivityController<ConnectorConversationActivity>, clip: ClipData) {
		val clipboard = on.get().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(clip)
		compose(on).onTextContextMenuItem(android.R.id.paste)
		ShadowLooper.idleMainLooper()
	}

	private fun commitImage(ic: InputConnection, editorInfo: EditorInfo, uri: Uri, mimeType: String) =
		InputConnectionCompat.commitContent(
			ic,
			editorInfo,
			InputContentInfoCompat(uri, ClipDescription("img", arrayOf(mimeType)), null),
			InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION,
			null,
		).also { ShadowLooper.idleMainLooper() }

	private class SyntheticMatrixConnector(
		private val base: AttachmentConfirmHarness.MediaConnector,
	) : ReadOnlyConnector by base,
		ConnectorImageSender by base,
		ConnectorTextSender {
		val sentImages = mutableListOf<Pair<String, String>>()
		override fun sendText(threadId: String, text: String) = true
		override fun sendImage(t: String, b: ByteArray, f: String, m: String) =
			base.sendImage(t, b, f, m).also { sentImages.add(t to m) }
	}
}
