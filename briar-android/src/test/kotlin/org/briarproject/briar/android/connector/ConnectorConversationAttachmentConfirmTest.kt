package org.briarproject.briar.android.connector

import android.content.ContentProvider
import android.content.ContentValues
import android.content.DialogInterface
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.view.View
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import java.util.concurrent.Executor
import org.briarproject.briar.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowLooper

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
