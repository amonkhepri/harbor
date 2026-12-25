package org.briarproject.briar.android.connector

import android.content.ContentProvider
import android.content.ContentValues
import android.content.DialogInterface
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.view.View
import android.widget.ImageView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.exifinterface.media.ExifInterface
import org.briarproject.briar.R
import org.briarproject.briar.android.matrix.MatrixShareTargetActivity
import org.junit.Assert.assertEquals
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
import java.io.InputStream
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class ConnectorConversationAttachmentConfirmTest {
	@get:Rule val rule = InstantTaskExecutorRule()

	private val harness = AttachmentConfirmHarness()
	private val uri = Uri.parse("content://details/1")
	private val details = DetailsProvider().also {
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
			{ detailsCursor("report.pdf", -1L) },
			{ throw SecurityException("synthetic") },
		)
		for (answer in unavailable) {
			details.answer = answer
			with(harness) {
				val activity = open()
				pickDocument(activity)
				assertEquals(text(R.string.connector_attach_confirm_file), message(activity))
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
		assertEquals(View.GONE, preview(activity).visibility)
		assertEquals(0, opened)
		io.runAll()

		assertEquals(View.VISIBLE, preview(activity).visibility)
		val bitmap = bitmap(activity)
		val limit = MatrixShareTargetActivity.PREVIEW_MAX_DIMENSION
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
		val sources = listOf<() -> InputStream>(
			{ byteArrayOf(1, 2, 3, 4).inputStream() },
			{ throw SecurityException("synthetic") },
		)
		for (source in sources) {
			shadowOf(RuntimeEnvironment.getApplication().contentResolver)
				.registerInputStream(uri, Replayable(source))
			val activity = open()

			pick(activity, "onImagePicked", uri)

			assertEquals(View.GONE, preview(activity).visibility)
			assertNull(preview(activity).drawable)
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
		val stale = preview(activity)

		recreate(activity)
		io.runAll()

		assertNull(stale.drawable)
		assertEquals(1, opened)
		assertEquals(View.VISIBLE, preview(activity).visibility)
	}

	@Test fun cancelledImageIsNeitherReadNorSent() = with(harness) {
		val io = queuedExecutor()
		serve(encoded(20, 10, Bitmap.CompressFormat.PNG))
		val activity = open()
		pick(activity, "onImagePicked", uri)

		click(activity, DialogInterface.BUTTON_NEGATIVE)
		io.runAll()

		assertNull(dialog(activity))
		assertEquals(0, opened)
		assertEquals(0, connector.imageSends)
	}

	private var opened = 0

	private fun serve(bytes: ByteArray) {
		shadowOf(RuntimeEnvironment.getApplication().contentResolver).registerInputStream(
			uri,
			Replayable {
				opened++
				bytes.inputStream()
			},
		)
	}

	private fun encoded(width: Int, height: Int, format: Bitmap.CompressFormat): ByteArray {
		val output = ByteArrayOutputStream()
		Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(format, 100, output)
		return output.toByteArray()
	}

	private fun preview(on: ActivityController<ConnectorConversationActivity>) =
		harness.dialog(on)!!.findViewById<ImageView>(R.id.connectorAttachConfirmPreview)!!

	private fun bitmap(on: ActivityController<ConnectorConversationActivity>) =
		(preview(on).drawable as BitmapDrawable).bitmap

	private fun AttachmentConfirmHarness.pickDocument(
		on: org.robolectric.android.controller.ActivityController<ConnectorConversationActivity>,
	) {
		on.get().findViewById<View>(R.id.connectorConversationFileButton).performClick()
		pick(on, "onFilePicked", uri)
	}

	private fun expected(res: Int): String {
		val context = RuntimeEnvironment.getApplication()
		val size = Formatter.formatFileSize(context, 2048L)
		return context.getString(res, "report.pdf", size, harness.roomName)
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
