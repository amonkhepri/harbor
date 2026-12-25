package org.briarproject.briar.android.connector

import android.content.ContentProvider
import android.content.ContentValues
import android.content.DialogInterface
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.exifinterface.media.ExifInterface
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorImageSender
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
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowLooper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class ConnectorConversationAttachmentConfirmTest {
	@get:Rule val rule = InstantTaskExecutorRule()

	private val harness = AttachmentConfirmHarness()
	private val uri = Uri.parse("content://details/1")
	private val details = DetailsProvider().also {
		val info = ProviderInfo().apply { authority = "details" }
		it.attachInfo(RuntimeEnvironment.getApplication(), info)
		ShadowContentResolver.registerProviderInternal("details", it)
	}

	@Test fun imageAndFileAreNamedWithTheirSize() = with(harness) {
		val image = open()
		pick(image, "onImagePicked", uri)
		assertEquals(expected(R.string.connector_attach_confirm_image_details), message(image))

		val file = open()
		pickDocument(file)
		assertEquals(expected(R.string.connector_attach_confirm_file_details), message(file))
	}

	@Test fun unavailableDetailsKeepTheGenericWording() {
		val unavailable = listOf<() -> Cursor?>(
			{ null },
			{ cursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)) },
			{ cursor(arrayOf(OpenableColumns.DISPLAY_NAME), "report.pdf") },
			{ cursor(arrayOf(OpenableColumns.SIZE), 2048L) },
			{ detailsCursor(null, 2048L) },
			{ detailsCursor("\u202E\u200B", 2048L) },
			{ detailsCursor("report.pdf", null) },
			{ detailsCursor("report.pdf", 0L) },
			{ detailsCursor("report.pdf", -1L) },
			{ throw SecurityException("synthetic") },
		)
		for (answer in unavailable) {
			details.answer = answer
			with(harness) {
				val activity = open()
				pickDocument(activity)
				assertEquals(text(R.string.connector_attach_confirm_file), message(activity))
				assertTrue(sendButton(activity).isEnabled)
			}
		}
	}

	@Test fun displayNameIsSanitized() = with(harness) {
		details.answer = { detailsCursor("/private/dir/re\u202Eport\n.pdf", 2048L) }
		val activity = open()

		pickDocument(activity)

		assertEquals(expected(R.string.connector_attach_confirm_file_details), message(activity))
	}

	@Test fun detailsAreQueriedOffTheUiThreadAndSurviveRotation() = with(harness) {
		val io = queuedExecutor()
		val activity = open()
		pickDocument(activity)
		assertEquals(text(R.string.connector_attach_confirm_file), message(activity))
		assertEquals(0, details.queries)

		recreate(activity)
		io.runAll()

		assertEquals(expected(R.string.connector_attach_confirm_file_details), message(activity))
	}

	@Test fun lateDetailsAfterARoomSwitchShowNothing() = with(harness) {
		val io = queuedExecutor()
		val activity = open()
		pickDocument(activity)

		activity.newIntent(intent("!other:example.org"))
		ShadowLooper.idleMainLooper()
		io.runAll()

		assertNull(dialog(activity))
		assertEquals(0, connector.fileSends)
	}

	@Test fun namedFileIsStillSentAfterConfirm() = with(harness) {
		val activity = open()
		org.robolectric.Shadows.shadowOf(activity.get().contentResolver)
			.registerInputStream(uri, byteArrayOf(1).inputStream())
		pickDocument(activity)

		click(activity, DialogInterface.BUTTON_POSITIVE)

		assertNull(dialog(activity))
		assertEquals(1, connector.fileSends)
	}

	@Test fun largeImageIsPreviewedDownsampledOffTheUiThread() = with(harness) {
		val io = queuedExecutor()
		serve(encoded(2000, 1000, Bitmap.CompressFormat.PNG))
		val activity = open()

		pick(activity, "onImagePicked", uri)
		assertNull(preview(activity))
		assertEquals(0, details.opened)
		io.runAll()

		val bitmap = bitmap(activity)
		val limit = ConnectorAttachmentConfirmDialogFragment.PREVIEW_MAX_DIMENSION
		assertTrue(bitmap.width in 1..limit && bitmap.height in 1..limit)
		assertEquals(expected(R.string.connector_attach_confirm_image_details), message(activity))
		assertEquals(0, connector.imageSends)
	}

	@Test fun rotatedImageIsPreviewedUpright() = with(harness) {
		val file = File.createTempFile("preview", ".jpg")
		file.writeBytes(encoded(40, 20, Bitmap.CompressFormat.JPEG))
		ExifInterface(file.path).apply {
			setAttribute(
				ExifInterface.TAG_ORIENTATION,
				ExifInterface.ORIENTATION_ROTATE_90.toString(),
			)
			saveAttributes()
		}
		serve(file.readBytes())
		file.delete()
		val activity = open()

		pick(activity, "onImagePicked", uri)

		assertEquals(20, bitmap(activity).width)
		assertEquals(40, bitmap(activity).height)
	}

	@Test fun unreadableImagesKeepTheTextAndCanStillBeConfirmed() = with(harness) {
		val sources = listOf<() -> ByteArray>(
			{ byteArrayOf(1, 2, 3, 4) },
			{ throw SecurityException("synthetic") },
		)
		for (source in sources) {
			details.image = source
			val activity = open()

			pick(activity, "onImagePicked", uri)

			assertNull(preview(activity))
			val panel = dialog(activity)!!.findViewById<View>(androidx.appcompat.R.id.customPanel)
			assertTrue(panel == null || panel.visibility == View.GONE)
			assertEquals(
				expected(R.string.connector_attach_confirm_image_details),
				message(activity),
			)
			assertTrue(dialog(activity)!!.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled)
		}
	}

	@Test fun previewIsRebuiltAfterRotation() = with(harness) {
		val io = queuedExecutor()
		serve(encoded(20, 10, Bitmap.CompressFormat.PNG))
		val activity = open()
		pick(activity, "onImagePicked", uri)

		recreate(activity)
		io.runAll()

		assertEquals(1, details.opened)
		assertNotNull(preview(activity))
	}

	@Test fun cancelledImageIsNeitherReadNorSent() = with(harness) {
		val io = queuedExecutor()
		serve(encoded(20, 10, Bitmap.CompressFormat.PNG))
		val activity = open()
		pick(activity, "onImagePicked", uri)

		click(activity, DialogInterface.BUTTON_NEGATIVE)
		io.runAll()

		assertNull(dialog(activity))
		assertEquals(0, details.opened)
		assertEquals(0, connector.imageSends)
	}

	@Test
	@Config(qualifiers = "w640dp-h320dp-land")
	fun shortLandscapeKeepsTheMessageAndButtonsInView() = with(harness) {
		serve(encoded(500, 2000, Bitmap.CompressFormat.PNG))
		val activity = open()

		pick(activity, "onImagePicked", uri)

		val metrics = activity.get().resources.displayMetrics
		val window = dialog(activity)!!.window!!.decorView
		window.measure(
			View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.AT_MOST),
			View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.AT_MOST),
		)
		window.layout(0, 0, window.measuredWidth, window.measuredHeight)
		val preview = preview(activity)!!
		assertTrue(preview.height in 1..metrics.heightPixels / 4)
		val content = preview.parent as View
		assertTrue(content.height <= (content.parent as View).height)
		val send = dialog(activity)!!.getButton(DialogInterface.BUTTON_POSITIVE)
		assertTrue(send.height > 0 && send.height >= send.measuredHeight)
		val visible = Rect(0, 0, send.width, send.height)
		(window as ViewGroup).offsetDescendantRectToMyCoords(send, visible)
		assertTrue(visible.bottom <= metrics.heightPixels)
	}

	@Test fun oversizeImageAndFileStateLimitAndDisableSend() = with(harness) {
		val overImage = ConnectorImageSender.MAX_IMAGE_BYTES + 1L
		serve(encoded(20, 10, Bitmap.CompressFormat.PNG))
		details.answer = { detailsCursor("photo.png", overImage) }
		val image = open()
		pick(image, "onImagePicked", uri)
		assertEquals(
			tooLarge(R.string.connector_attach_too_large_image_details, "photo.png", overImage),
			message(image),
		)
		assertFalse(sendButton(image).isEnabled)
		assertNull(preview(image))
		assertEquals(0, details.opened)
		click(image, DialogInterface.BUTTON_NEGATIVE)
		assertNull(dialog(image))
		assertEquals(0, connector.imageSends)

		val overFile = ConnectorFileSender.MAX_FILE_BYTES + 1L
		details.answer = { detailsCursor("archive.zip", overFile) }
		val file = open()
		pickDocument(file)
		assertEquals(
			tooLarge(R.string.connector_attach_too_large_file_details, "archive.zip", overFile),
			message(file),
		)
		assertFalse(sendButton(file).isEnabled)
		assertFalse(fileButton(file).isEnabled)
		click(file, DialogInterface.BUTTON_NEGATIVE)
		assertNull(dialog(file))
		assertTrue(fileButton(file).isEnabled)
		assertEquals(0, connector.fileSends)

		details.answer = { cursor(arrayOf(OpenableColumns.SIZE), overFile) }
		val unnamed = open()
		pickDocument(unnamed)
		assertEquals(tooLarge(R.string.connector_attach_too_large_file, null, overFile), message(unnamed))
		assertFalse(sendButton(unnamed).isEnabled)
	}

	@Test fun exactLimitImageAndFileStaySendable() = with(harness) {
		val imageLimit = ConnectorImageSender.MAX_IMAGE_BYTES.toLong()
		serve(encoded(20, 10, Bitmap.CompressFormat.PNG))
		details.answer = { detailsCursor("report.pdf", imageLimit) }
		val image = open()
		pick(image, "onImagePicked", uri)
		assertEquals(
			expected(R.string.connector_attach_confirm_image_details, imageLimit),
			message(image),
		)
		assertTrue(sendButton(image).isEnabled)
		assertNotNull(preview(image))

		val fileLimit = ConnectorFileSender.MAX_FILE_BYTES.toLong()
		details.answer = { detailsCursor("report.pdf", fileLimit) }
		val file = open()
		pickDocument(file)
		assertEquals(expected(R.string.connector_attach_confirm_file_details, fileLimit), message(file))
		assertTrue(sendButton(file).isEnabled)
	}

	@Test fun lateOversizeQueryDisablesSendAndCancelCleansUp() = with(harness) {
		val io = queuedExecutor()
		val overFile = ConnectorFileSender.MAX_FILE_BYTES + 1L
		details.answer = { detailsCursor("report.pdf", overFile) }
		val activity = open()
		pickDocument(activity)
		assertEquals(text(R.string.connector_attach_confirm_file), message(activity))
		assertTrue(sendButton(activity).isEnabled)

		io.runAll()
		val expectedMsg =
			tooLarge(R.string.connector_attach_too_large_file_details, "report.pdf", overFile)
		assertEquals(expectedMsg, message(activity))
		assertFalse(sendButton(activity).isEnabled)

		recreate(activity)
		io.runAll()
		assertEquals(expectedMsg, message(activity))
		assertFalse(sendButton(activity).isEnabled)

		val queriesBefore = details.queries
		val cancelled = open()
		pickDocument(cancelled)
		click(cancelled, DialogInterface.BUTTON_NEGATIVE)
		io.runAll()
		assertNull(dialog(cancelled))
		assertEquals(queriesBefore, details.queries)
		assertTrue(fileButton(cancelled).isEnabled)
		assertEquals(0, connector.fileSends)
	}

	private fun sendButton(on: ActivityController<ConnectorConversationActivity>) =
		harness.dialog(on)!!.getButton(DialogInterface.BUTTON_POSITIVE)

	private fun fileButton(on: ActivityController<ConnectorConversationActivity>) =
		on.get().findViewById<View>(R.id.connectorConversationFileButton)

	private fun serve(bytes: ByteArray) {
		details.image = { bytes }
	}

	private fun encoded(width: Int, height: Int, format: Bitmap.CompressFormat): ByteArray {
		val output = ByteArrayOutputStream()
		Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(format, 100, output)
		return output.toByteArray()
	}

	private fun preview(on: ActivityController<ConnectorConversationActivity>) =
		harness.dialog(on)!!.findViewById<ImageView>(R.id.connectorAttachConfirmPreview)

	private fun bitmap(on: ActivityController<ConnectorConversationActivity>) =
		(preview(on)!!.drawable as BitmapDrawable).bitmap

	private fun AttachmentConfirmHarness.pickDocument(
		on: org.robolectric.android.controller.ActivityController<ConnectorConversationActivity>,
	) {
		on.get().findViewById<View>(R.id.connectorConversationFileButton).performClick()
		pick(on, "onFilePicked", uri)
	}

	private fun expected(res: Int, sizeBytes: Long = 2048L): String {
		val context = RuntimeEnvironment.getApplication()
		val size = Formatter.formatFileSize(context, sizeBytes)
		return context.getString(res, "report.pdf", size, harness.roomName)
	}

	private fun tooLarge(res: Int, name: String?, sizeBytes: Long): String {
		val context = RuntimeEnvironment.getApplication()
		val size = Formatter.formatFileSize(context, sizeBytes)
		val limit = context.getString(R.string.connector_attach_limit_mib, 10L)
		return if (name != null) {
			context.getString(res, name, size, limit)
		} else {
			context.getString(res, size, limit)
		}
	}

	private fun queuedExecutor(): QueuedExecutor {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		return QueuedExecutor().also { `when`(app.component.ioExecutor()).thenReturn(it) }
	}

	private class QueuedExecutor : Executor {
		private val tasks = ArrayDeque<Runnable>()

		override fun execute(command: Runnable) {
			tasks.add(command)
		}

		fun runAll() {
			while (tasks.isNotEmpty()) tasks.removeFirst().run()
			ShadowLooper.idleMainLooper()
		}
	}

	private class DetailsProvider : ContentProvider() {
		var queries = 0
		var opened = 0
		var image: (() -> ByteArray)? = null
		var answer: () -> Cursor? = { detailsCursor("report.pdf", 2048L) }

		override fun query(
			uri: Uri,
			projection: Array<out String>?,
			selection: String?,
			selectionArgs: Array<out String>?,
			sortOrder: String?,
		): Cursor? {
			queries++
			return answer()
		}

		override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
			val bytes = image?.invoke() ?: throw FileNotFoundException("synthetic")
			opened++
			val file = File.createTempFile("picked", null).apply { writeBytes(bytes) }
			return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
		}

		override fun onCreate() = true
		override fun getType(uri: Uri) = "application/pdf"
		override fun insert(uri: Uri, values: ContentValues?): Uri? = null
		override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
		override fun update(
			uri: Uri,
			values: ContentValues?,
			selection: String?,
			selectionArgs: Array<out String>?,
		) = 0
	}
}

private fun cursor(columns: Array<String>, vararg row: Any?) = MatrixCursor(columns).apply {
	if (row.isNotEmpty()) addRow(row)
}

private fun detailsCursor(name: String?, size: Long?) =
	cursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), name, size)
