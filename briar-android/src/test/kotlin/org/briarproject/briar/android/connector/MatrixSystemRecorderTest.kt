package org.briarproject.briar.android.connector

import android.app.Activity.RESULT_CANCELED
import android.app.Activity.RESULT_OK
import android.content.DialogInterface.BUTTON_NEGATIVE
import android.content.DialogInterface.BUTTON_POSITIVE
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore.Audio.Media
import android.provider.OpenableColumns
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import java.io.InputStream
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixSystemRecorderTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val harness = AttachmentConfirmHarness()
	private val app = RuntimeEnvironment.getApplication()
	private val uri = Uri.parse("content://picker/memo")
	private var reportedSize: Long? = 4L
	private val activity by lazy {
		`when`(harness.provider.getType(uri)).thenReturn("audio/mp4")
		val cols = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
		`when`(harness.provider.query(uri, cols, null, null, null)).thenAnswer {
			MatrixCursor(cols).apply { addRow(arrayOf("memo.m4a", reportedSize)) }
		}
		harness.open()
	}

	private fun record() {
		harness.attachButton(activity).performClick()
		ShadowLooper.idleMainLooper()
		val list = activity.get().activeImageSourceDialog!!.listView
		assertEquals(app.getString(R.string.connector_record_audio), list.adapter.getItem(3))
		list.performItemClick(list.getChildAt(3), 3, 3L)
		ShadowLooper.idleMainLooper()
	}

	private fun launch(): Int {
		val info = ResolveInfo().apply {
			activityInfo = ActivityInfo().apply {
				packageName = "org.example.recorder"
				name = "Recorder"
			}
		}
		shadowOf(app.packageManager).addResolveInfoForIntent(Intent(Media.RECORD_SOUND_ACTION), info)
		record()
		val launched = shadowOf(activity.get()).nextStartedActivityForResult
		assertEquals(Media.RECORD_SOUND_ACTION, launched.intent.action)
		assertEquals(
			ConnectorFileSender.MAX_FILE_BYTES.toLong(),
			launched.intent.getLongExtra(Media.EXTRA_MAX_BYTES, -1L),
		)
		assertFalse(harness.attachButton(activity).isEnabled)
		return launched.requestCode
	}

	private fun deliver(code: Int, result: Int, data: Uri? = null) {
		activity.get().activityResultRegistry
			.dispatchResult(code, result, data?.let { Intent().setData(it) })
		ShadowLooper.idleMainLooper()
	}

	private fun assertRejected(noticeRes: Int? = null) {
		assertNull(harness.dialog(activity))
		if (noticeRes != null) {
			val id = com.google.android.material.R.id.snackbar_text
			assertEquals(app.getString(noticeRes), activity.get().findViewById<TextView>(id).text)
		}
		assertTrue(harness.attachButton(activity).isEnabled)
		assertEquals(0, harness.connector.fileSends)
	}

	private fun serve(stream: InputStream) =
		shadowOf(app.contentResolver).registerInputStream(uri, stream)

	@Test fun returnedUriConfirmsAcrossRotationAndSendsAudio() {
		serve(byteArrayOf(1, 2, 3, 4).inputStream())
		val code = launch()
		harness.recreate(activity)
		deliver(code, RESULT_OK, uri)
		assertTrue(harness.message(activity).contains("memo.m4a"))
		assertEquals(0, harness.connector.fileSends)
		harness.click(activity, BUTTON_POSITIVE)
		assertEquals(1, harness.connector.fileSends)
		assertEquals(0, harness.connector.imageSends)
		verify(harness.provider).getType(uri)
		assertTrue(harness.attachButton(activity).isEnabled)
	}

	@Test fun cancelFromRecorderOrConfirmationReleasesComposerWithoutReading() {
		serve(object : InputStream() {
			override fun read(): Int = throw AssertionError("unexpected read")
		})
		deliver(launch(), RESULT_CANCELED)
		assertRejected()
		deliver(launch(), RESULT_OK, uri)
		harness.click(activity, BUTTON_NEGATIVE)
		assertRejected()
	}

	@Test fun noRecorderShowsNoticeAndKeepsComposerEnabled() {
		record()
		assertNull(shadowOf(activity.get()).nextStartedActivityForResult)
		assertRejected(R.string.connector_record_audio_no_recorder)
	}

	@Test fun nonContentOwnProviderAndMissingUrisAreRefused() {
		val own = "${app.packageName}.connector.fileprovider"
		val bad = listOf(
			null,
			"file:///tmp/memo.m4a",
			"https://example.org/memo.m4a",
			"content:opaque",
			"content://$own/a",
			"content://0@$own/a",
		)
		for (candidate in bad) {
			deliver(launch(), RESULT_OK, candidate?.let(Uri::parse))
			assertRejected(R.string.connector_record_audio_failed)
		}
	}

	@Test fun unreadableAndEmptyResultsFailCleanlyOnConfirm() {
		val denied = object : InputStream() {
			override fun read(): Int = throw SecurityException("denied")
		}
		for (source in listOf(denied, ByteArray(0).inputStream())) {
			serve(source)
			deliver(launch(), RESULT_OK, uri)
			harness.click(activity, BUTTON_POSITIVE)
			assertRejected(R.string.connector_file_failed)
		}
	}

	@Test fun oversizeResultBlocksKnownSizeAndRejectsUnknownSizeStream() {
		reportedSize = ConnectorFileSender.MAX_FILE_BYTES + 1L
		deliver(launch(), RESULT_OK, uri)
		assertFalse(harness.dialog(activity)!!.getButton(BUTTON_POSITIVE).isEnabled)
		harness.click(activity, BUTTON_NEGATIVE)
		assertRejected()
		reportedSize = null
		serve(ByteArray(ConnectorFileSender.MAX_FILE_BYTES + 1).inputStream())
		deliver(launch(), RESULT_OK, uri)
		harness.click(activity, BUTTON_POSITIVE)
		assertRejected(R.string.connector_file_failed)
	}

	@Test fun roomSwitchDiscardsPendingRecorderAndUnconfirmedAudio() {
		val pending = launch()
		activity.newIntent(harness.intent("!other:example.org"))
		ShadowLooper.idleMainLooper()
		deliver(pending, RESULT_OK, uri)
		assertRejected()
		deliver(launch(), RESULT_OK, uri)
		activity.newIntent(harness.intent("!third:example.org"))
		ShadowLooper.idleMainLooper()
		assertRejected()
	}
}
