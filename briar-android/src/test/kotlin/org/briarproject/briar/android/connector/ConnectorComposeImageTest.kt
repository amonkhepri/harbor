package org.briarproject.briar.android.connector

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import android.webkit.MimeTypeMap
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.content.FileProvider
import androidx.core.view.ContentInfoCompat
import androidx.core.view.ViewCompat
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.lifecycle.ViewModelProvider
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
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class ConnectorComposeImageTest {
	@get:Rule val rule = InstantTaskExecutorRule()

	private val harness = AttachmentConfirmHarness()
	private val image2 = Uri.parse("content://picker/image/2")
	private val videoUri = Uri.parse("content://picker/video/1")
	private val matrix = SyntheticMatrixConnector(harness.connector)
	private val app =
		RuntimeEnvironment.getApplication() as ConnectorConversationActivityTest.LifecycleApplication

	init {
		ConnectorDraftStore.clearAll()
		`when`(harness.provider.getType(image2)).thenReturn("image/png")
		`when`(harness.provider.getType(videoUri)).thenReturn("video/mp4")
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(matrix))
	}

	@After fun resetDrafts() {
		ConnectorDraftStore.clearAll()
		resetFileProviderCache()
	}

	/** FileProvider caches its roots, which differ between Robolectric tests. */
	private fun resetFileProviderCache() {
		FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
			.let { (it.get(null) as MutableMap<*, *>).clear() }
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
		assertTrue(uploadState(activity).hasActiveUnconfirmedGrant())
		assertEquals("", compose(activity).text.toString())
		assertTrue(matrix.sentImages.isEmpty())
		click(activity, DialogInterface.BUTTON_NEGATIVE)
		assertNull(dialog(activity))
		assertFalse(uploadState(activity).hasActiveUnconfirmedGrant())
		assertTrue(matrix.sentImages.isEmpty())
	}

	@Test fun keyboardGrantSurvivesRecreationAndReleasesAfterSend() = with(harness) {
		val activity = openReady()
		val grantInfo = mock(InputContentInfo::class.java)
		assertNull(deliverImePayload(activity, image, "image/png", grantInfo))
		assertTrue(uploadState(activity).hasActiveUnconfirmedGrant())
		verify(grantInfo, never()).releasePermission()
		val recreated = recreate(activity)
		assertNotNull(dialog(recreated))
		assertTrue(uploadState(recreated).hasActiveUnconfirmedGrant())
		verify(grantInfo, never()).releasePermission()
		shadowOf(recreated.get().contentResolver)
			.registerInputStream(image, byteArrayOf(1, 2, 3).inputStream())
		click(recreated, DialogInterface.BUTTON_POSITIVE)
		assertEquals(listOf(roomId to "image/png"), matrix.sentImages)
		assertFalse(uploadState(recreated).hasActiveUnconfirmedGrant())
		assertFalse(uploadState(recreated).hasActiveUploadGrant())
		verify(grantInfo).releasePermission()
	}

	@Test fun api31StylePayloadWithoutExtrasIsRetainedAcrossRecreationUntilSend() = with(harness) {
		val activity = openReady()
		assertNull(deliverImePayload(activity, image, "image/png", inputContentInfo = null))
		assertTrue(uploadState(activity).hasActiveUnconfirmedGrant())
		val recreated = recreate(activity)
		assertTrue(uploadState(recreated).hasActiveUnconfirmedGrant())
		shadowOf(recreated.get().contentResolver)
			.registerInputStream(image, byteArrayOf(1, 2, 3).inputStream())
		click(recreated, DialogInterface.BUTTON_POSITIVE)
		assertEquals(listOf(roomId to "image/png"), matrix.sentImages)
		assertFalse(uploadState(recreated).hasActiveUnconfirmedGrant())
		assertFalse(uploadState(recreated).hasActiveUploadGrant())
	}

	@Test fun confirmedGrantSurvivesRoomSwitchAndDestroyUntilIoFinishes() = with(harness) {
		val queued = ArrayDeque<Runnable>()
		`when`(app.component.ioExecutor()).thenReturn(Executor { queued.add(it) })
		val activity = openReady()
		drain(queued)
		val grantInfo = mock(InputContentInfo::class.java)
		assertNull(deliverImePayload(activity, image, "image/png", grantInfo))
		drain(queued)
		click(activity, DialogInterface.BUTTON_POSITIVE)
		assertFalse(uploadState(activity).hasActiveUnconfirmedGrant())
		assertTrue(uploadState(activity).hasActiveUploadGrant())
		verify(grantInfo, never()).releasePermission()
		val state = uploadState(activity)
		activity.newIntent(intent("!other:example.org"))
		ShadowLooper.idleMainLooper()
		assertTrue(state.hasActiveUploadGrant())
		verify(grantInfo, never()).releasePermission()
		activity.destroy()
		ShadowLooper.idleMainLooper()
		assertTrue(state.hasActiveUploadGrant())
		verify(grantInfo, never()).releasePermission()
		drain(queued)
		assertEquals(listOf(roomId to "image/png"), matrix.sentImages)
		assertFalse(state.hasActiveUploadGrant())
		verify(grantInfo).releasePermission()
	}

	@Test fun failedImageGrantSurvivesSubsequentInsertAndPickForRetry() = with(harness) {
		connector.succeed = false
		val activity = openReady()
		val failedGrant = mock(InputContentInfo::class.java)
		assertNull(deliverImePayload(activity, image, "image/png", failedGrant))
		click(activity, DialogInterface.BUTTON_POSITIVE)
		assertTrue(uploadState(activity).hasActiveUploadGrant())
		verify(failedGrant, never()).releasePermission()
		val secondGrant = mock(InputContentInfo::class.java)
		assertNull(deliverImePayload(activity, image2, "image/png", secondGrant))
		click(activity, DialogInterface.BUTTON_NEGATIVE)
		verify(secondGrant).releasePermission()
		verify(failedGrant, never()).releasePermission()
		assertTrue(uploadState(activity).hasActiveUploadGrant())
		pickImage(activity)
		click(activity, DialogInterface.BUTTON_NEGATIVE)
		verify(failedGrant, never()).releasePermission()
		assertTrue(uploadState(activity).hasActiveUploadGrant())
		connector.succeed = true
		shadowOf(activity.get().contentResolver)
			.registerInputStream(image, byteArrayOf(1, 2, 3).inputStream())
		retry(activity)
		assertEquals(2, matrix.sentImages.size)
		assertFalse(uploadState(activity).hasActiveUploadGrant())
		verify(failedGrant).releasePermission()
	}

	@Test fun unsupportedTypesAndNonContentUrisAreRejected() = with(harness) {
		val activity = openReady()
		val editorInfo = EditorInfo()
		val ic = compose(activity).onCreateInputConnection(editorInfo)!!
		assertFalse(commitImage(ic, editorInfo, videoUri, "video/mp4"))
		assertFalse(commitImage(ic, editorInfo, file, "image/png"))
		for (badUri in listOf(Uri.parse("file:///tmp/a.png"), Uri.parse("https://example.com/a.png"))) {
			val grantInfo = mock(InputContentInfo::class.java)
			assertNotNull(deliverImePayload(activity, badUri, "image/png", grantInfo))
			verify(grantInfo).releasePermission()
		}
		assertNull(dialog(activity))
		assertEquals("", compose(activity).text.toString())
		assertTrue(matrix.sentImages.isEmpty())
	}

	@Test fun nonImageUriAndPlainTextFlagPastesFallThroughToEditText() = with(harness) {
		val activity = openReady()
		paste(activity, ClipData.newRawUri("link", Uri.parse("https://example.com")))
		assertNull(dialog(activity))
		assertEquals("https://example.com", compose(activity).text.toString())
		compose(activity).setText("")
		paste(
			activity,
			ClipData(
				ClipDescription("link", arrayOf("text/plain", "text/uri-list")),
				ClipData.Item("Example", null, Uri.parse("https://example.com")),
			),
		)
		assertNull(dialog(activity))
		assertEquals("Example", compose(activity).text.toString())
		compose(activity).setText("")
		paste(
			activity,
			ClipData(
				ClipDescription("img", arrayOf("image/png")),
				ClipData.Item("caption", null, image),
			),
			menuId = android.R.id.pasteAsPlainText,
		)
		assertNull(dialog(activity))
		assertEquals("caption", compose(activity).text.toString())
		assertTrue(matrix.sentImages.isEmpty())
	}

	@Test fun sendInFlightRejectsPastedAndKeyboardImages() = with(harness) {
		val queued = ArrayDeque<Runnable>()
		`when`(app.component.ioExecutor()).thenReturn(Executor { queued.add(it) })
		val activity = openReady()
		drain(queued)
		val editorInfo = EditorInfo()
		val ic = compose(activity).onCreateInputConnection(editorInfo)!!
		compose(activity).setText("hello")
		activity.get().findViewById<View>(R.id.connectorConversationSendButton).performClick()
		assertFalse(commitImage(ic, editorInfo, image, "image/png"))
		paste(activity, ClipData.newUri(activity.get().contentResolver, "img", image))
		assertNull(dialog(activity))
		assertEquals("hello", compose(activity).text.toString())
		assertTrue(matrix.sentImages.isEmpty())
	}

	@Test fun roomSwitchDiscardsPendingImageAndTargetsNewRoom() = with(harness) {
		val activity = openReady()
		val grantInfo = mock(InputContentInfo::class.java)
		assertNull(deliverImePayload(activity, image, "image/png", grantInfo))
		assertNotNull(dialog(activity))
		activity.newIntent(intent("!other:example.org"))
		ShadowLooper.idleMainLooper()
		assertNull(dialog(activity))
		assertFalse(uploadState(activity).hasActiveUnconfirmedGrant())
		verify(grantInfo).releasePermission()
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

	@Test fun imageCopiedInTheViewerPastesAfterItsSourceIsGone() = with(harness) {
		registerOwnProviderTypes()
		val staged = File(app.cacheDir, "matrix_attachments/source/photo.png")
		staged.parentFile!!.mkdirs()
		staged.writeBytes(byteArrayOf(1, 2, 3))
		val viewer = Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(app, staged),
		).get()
		viewer.ioExecutor = Executor { it.run() }
		viewer.copyImage("image/png")
		ShadowLooper.idleMainLooper()
		val activity = openReady()
		assertFalse(staged.exists())
		val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

		paste(activity, clipboard.primaryClip!!)

		assertNotNull(dialog(activity))
		assertEquals("", compose(activity).text.toString())
		click(activity, DialogInterface.BUTTON_POSITIVE)
		assertEquals(listOf(roomId to "image/png"), matrix.sentImages)
	}

	@Test fun otherOwnProviderImagesStayRejected() = with(harness) {
		registerOwnProviderTypes()
		val activity = openReady()
		val root = "content://${app.packageName}.connector.fileprovider/matrix_attachments"

		for (path in listOf("source/photo.png", "clipboard/..%2Fsource/photo.png")) {
			val item = ClipData.Item(Uri.parse("$root/$path"))
			paste(activity, ClipData("img", arrayOf("image/png"), item))
			assertNull(dialog(activity))
		}
	}

	private fun registerOwnProviderTypes() {
		shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypMapping("png", "image/png")
		resetFileProviderCache()
	}

	private fun openReady() = harness.open().also {
		shadowOf(it.get().contentResolver)
			.registerInputStream(harness.image, byteArrayOf(1, 2, 3).inputStream())
	}

	private fun uploadState(on: ActivityController<ConnectorConversationActivity>) =
		ViewModelProvider(on.get())[ConnectorImageUploadState::class.java]

	private fun compose(on: ActivityController<ConnectorConversationActivity>) =
		on.get().findViewById<ConnectorComposeText>(R.id.connectorConversationComposeText)

	private fun drain(queued: ArrayDeque<Runnable>) {
		while (queued.isNotEmpty()) queued.removeFirst().run()
		ShadowLooper.idleMainLooper()
	}

	private fun paste(
		on: ActivityController<ConnectorConversationActivity>,
		clip: ClipData,
		menuId: Int = android.R.id.paste,
	) {
		val clipboard = on.get().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		clipboard.setPrimaryClip(clip)
		compose(on).onTextContextMenuItem(menuId)
		ShadowLooper.idleMainLooper()
	}

	private fun deliverImePayload(
		on: ActivityController<ConnectorConversationActivity>,
		uri: Uri,
		mimeType: String,
		inputContentInfo: InputContentInfo?,
	): ContentInfoCompat? {
		val clip = ClipData(ClipDescription("img", arrayOf(mimeType)), ClipData.Item(uri))
		val builder = ContentInfoCompat.Builder(clip, ContentInfoCompat.SOURCE_INPUT_METHOD)
		if (inputContentInfo != null) {
			builder.setExtras(
				Bundle().apply {
					putParcelable("androidx.core.view.extra.INPUT_CONTENT_INFO", inputContentInfo)
				},
			)
		}
		return ViewCompat.performReceiveContent(compose(on), builder.build())
			.also { ShadowLooper.idleMainLooper() }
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
