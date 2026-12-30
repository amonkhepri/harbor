package org.briarproject.briar.android.connector

import android.app.Activity
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.DialogInterface.BUTTON_NEGATIVE
import android.content.DialogInterface.BUTTON_POSITIVE
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.View
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixMultiFilePickTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val harness = AttachmentConfirmHarness()
	private val attempts = mutableListOf<Int>()
	private var large = false
	private var unknownSize = false
	private var failSecond = false
	private var afterSend: () -> Unit = {}

	private fun select(count: Int) = with(harness) {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		val sender = object : ReadOnlyConnector by connector, ConnectorFileSender {
			override fun prepareFileSend(threadId: String) =
				ConnectorFileSender.PreparedFileSend { bytes, name, _ ->
					assertEquals(roomId, threadId)
					assertEquals("document", name)
					attempts.add(bytes.single().toInt())
					afterSend()
					!failSecond || attempts.last() != 2
				}
		}
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(sender))
		val docs = Documents()
		docs.attachInfo(app, ProviderInfo().apply { authority = "docs" })
		ShadowContentResolver.registerProviderInternal("docs", docs)
		val activity = open()
		val files = (1..count).map {
			val uri = Uri.parse("content://docs/$it")
			shadowOf(app.contentResolver).registerInputStream(uri, byteArrayOf(it.toByte()).inputStream())
			uri
		}
		activity.get().findViewById<View>(R.id.connectorConversationFileButton).performClick()
		val launch = shadowOf(activity.get()).nextStartedActivityForResult
		assertTrue(launch.intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
		val result = Intent()
		if (count == 1) {
			result.data = files.first()
		} else if (count > 1) {
			result.clipData = ClipData.newRawUri("files", files.first()).apply {
				files.drop(1).forEach { addItem(ClipData.Item(it)) }
			}
		}
		val code = if (count == 0) Activity.RESULT_CANCELED else Activity.RESULT_OK
		activity.get().activityResultRegistry.dispatchResult(launch.requestCode, code, result)
		ShadowLooper.idleMainLooper()
		activity
	}

	@Test fun singleDocumentStillUsesItsConfirmation() = with(harness) {
		val activity = select(1)
		assertTrue(message(activity).contains("report1.pdf"))
		click(activity, BUTTON_POSITIVE)
		assertEquals(listOf(1), attempts)
	}

	@Test fun oneConfirmationListsFiveNamesAndSendsInOrderAfterRotation() = with(harness) {
		val activity = recreate(select(5))
		val question = message(activity)
		assertTrue(question.contains("5 files"))
		assertTrue(question.contains(roomName))
		for (i in 1..5) assertTrue(question.contains("report$i.pdf"))
		assertTrue(attempts.isEmpty())
		click(activity, BUTTON_POSITIVE)
		assertEquals((1..5).toList(), attempts)
		assertNull(dialog(activity))
	}

	@Test fun restoredConfirmationWithoutSenderAsksToSelectAgain() = with(harness) {
		val state = Bundle()
		select(3).pause().saveInstanceState(state).stop().destroy()
		val restored = open(state)
		click(restored, BUTTON_POSITIVE)
		assertEquals(text(R.string.matrix_reselect_files), ShadowToast.getTextOfLatestToast())
		assertNull(dialog(restored))
		assertTrue(attachButton(restored).isEnabled)
		assertTrue(attempts.isEmpty())
	}

	@Test fun tooManyRejectsTheWholePick() = with(harness) {
		val activity = select(6)
		assertNull(dialog(activity))
		assertTrue(attachButton(activity).isEnabled)
		assertTrue(attempts.isEmpty())
	}

	@Test fun oversizeBlocksConfirmation() = with(harness) {
		large = true
		val activity = select(3)
		assertTrue(message(activity).contains("report2.pdf"))
		assertFalse(dialog(activity)!!.getButton(BUTTON_POSITIVE).isEnabled)
		assertTrue(attempts.isEmpty())
	}

	@Test fun cancelledPickerReleasesComposer() = with(harness) {
		val activity = select(0)
		assertNull(dialog(activity))
		assertTrue(attachButton(activity).isEnabled)
		assertTrue(attempts.isEmpty())
	}

	@Test fun cancelReleasesComposer() = with(harness) {
		val activity = select(3)
		click(activity, BUTTON_NEGATIVE)
		assertTrue(attachButton(activity).isEnabled)
		assertTrue(attempts.isEmpty())
	}

	@Test fun unknownSizeOverLimitReportsFailedPositionAndUnsentCount() = with(harness) {
		unknownSize = true
		val activity = select(3)
		shadowOf(activity.get().contentResolver).registerInputStream(
			Uri.parse("content://docs/2"),
			ByteArray(ConnectorFileSender.MAX_FILE_BYTES + 1).inputStream(),
		)
		click(activity, BUTTON_POSITIVE)
		assertEquals(listOf(1), attempts)
		val id = com.google.android.material.R.id.snackbar_text
		val notice = activity.get().findViewById<TextView>(id)
		assertEquals(activity.get().getString(R.string.matrix_batch_failed, 2, 3, 2), notice.text)
		assertTrue(attachButton(activity).isEnabled)
	}

	@Test fun retryResumesWithoutRepeatingFirstFile() = with(harness) {
		failSecond = true
		val activity = select(3)
		click(activity, BUTTON_POSITIVE)
		assertEquals(listOf(1, 2), attempts)
		failSecond = false
		retry(activity)
		assertEquals(listOf(1, 2, 2, 3), attempts)
	}

	@Test fun switchingRoomsDuringSendDropsTheTailAndRetry() = with(harness) {
		val activity = select(3)
		afterSend = { activity.newIntent(intent("!other:example.org")) }
		click(activity, BUTTON_POSITIVE)
		assertEquals(listOf(1), attempts)
		assertTrue(attachButton(activity).isEnabled)
	}

	private inner class Documents : ContentProvider() {
		override fun query(
			uri: Uri,
			projection: Array<out String>?,
			selection: String?,
			selectionArgs: Array<out String>?,
			sortOrder: String?,
		): MatrixCursor {
			val id = uri.lastPathSegment
			val size = when {
				unknownSize -> null
				large && id == "2" -> ConnectorFileSender.MAX_FILE_BYTES + 1
				else -> 1
			}
			return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
				addRow(arrayOf("report$id.pdf", size))
			}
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
