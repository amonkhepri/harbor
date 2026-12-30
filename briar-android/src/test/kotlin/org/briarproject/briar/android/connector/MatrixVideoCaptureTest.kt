package org.briarproject.briar.android.connector

import android.Manifest
import android.app.Activity
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.content.FileProvider
import java.io.File
import java.io.RandomAccessFile
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixVideoCaptureTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val harness = AttachmentConfirmHarness()
	private val app = RuntimeEnvironment.getApplication()
	private val activity by lazy { harness.open() }

	@After fun resetProvider() {
		FileProvider::class.java.getDeclaredField("sCache")
			.apply { isAccessible = true }
			.let { (it.get(null) as? MutableMap<*, *>)?.clear() }
	}

	private fun record() {
		harness.attachButton(activity).performClick()
		ShadowLooper.idleMainLooper()
		val list = activity.get().activeImageSourceDialog!!.listView
		assertEquals("Record video", list.adapter.getItem(2))
		list.performItemClick(list.getChildAt(2), 2, 2L)
		ShadowLooper.idleMainLooper()
	}

	private fun captures() = File(app.cacheDir, ConnectorConversationActivity.ATTACHMENTS_DIR_NAME)
		.listFiles { file -> file.name.startsWith("capture-") }?.toList().orEmpty()

	private fun capture(result: Int, rotate: Boolean = false, size: Long = 3): File {
		shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
		record()
		val launch = shadowOf(activity.get()).nextStartedActivityForResult
		val intent = launch.intent
		assertEquals(MediaStore.ACTION_VIDEO_CAPTURE, intent.action)
		val limit = ConnectorFileSender.MAX_FILE_BYTES.toLong()
		assertEquals(limit, intent.getLongExtra(MediaStore.EXTRA_SIZE_LIMIT, -1))
		@Suppress("DEPRECATION")
		val output = intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT)!!
		assertEquals("${app.packageName}.connector.fileprovider", output.authority)
		assertEquals(output, intent.clipData!!.getItemAt(0).uri)
		assertTrue(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
		val dir = captures().single()
		if (rotate) harness.recreate(activity)
		RandomAccessFile(File(dir, "video.mp4"), "rw").use { it.setLength(size) }
		activity.get().activityResultRegistry.dispatchResult(launch.requestCode, result, null)
		ShadowLooper.idleMainLooper()
		return dir
	}

	@Test fun rotationKeepsRecordingUntilConfirmed() {
		val dir = capture(Activity.RESULT_OK, rotate = true)
		assertTrue(dir.exists())
		assertEquals(0, harness.connector.fileSends)
		harness.click(activity, DialogInterface.BUTTON_POSITIVE)
		assertEquals(1, harness.connector.fileSends)
		assertEquals(0, harness.connector.imageSends)
		assertFalse(dir.exists())
	}

	@Test fun confirmedVideoSurvivesFinishUntilQueuedSendCompletes() {
		val dir = capture(Activity.RESULT_OK)
		val pending = ArrayDeque<Runnable>()
		activity.get().ioExecutor = java.util.concurrent.Executor { pending.addLast(it) }
		harness.click(activity, DialogInterface.BUTTON_POSITIVE)
		assertEquals(0, harness.connector.fileSends)
		activity.get().finish()
		activity.pause().stop().destroy()
		assertTrue(dir.exists())
		while (pending.isNotEmpty()) pending.removeFirst().run()
		assertEquals(1, harness.connector.fileSends)
		assertFalse(dir.exists())
	}

	@Test fun cancelFromCameraOrConfirmationDeletesOutput() {
		assertFalse(capture(Activity.RESULT_CANCELED).exists())
		assertNull(harness.dialog(activity))
		val dir = capture(Activity.RESULT_OK)
		harness.click(activity, DialogInterface.BUTTON_NEGATIVE)
		assertFalse(dir.exists())
		assertEquals(0, harness.connector.fileSends)
	}

	@Test fun emptyAndOversizedRecordingsAreDiscarded() {
		for (size in listOf(0L, ConnectorFileSender.MAX_FILE_BYTES + 1L)) {
			assertFalse(capture(Activity.RESULT_OK, size = size).exists())
			assertNull(harness.dialog(activity))
		}
		assertEquals(0, harness.connector.fileSends)
	}

	@Test fun missingCameraReleasesOutputAndComposer() {
		shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
		activity.get()
		shadowOf(app).checkActivities(true)
		record()
		assertTrue(captures().isEmpty())
		assertTrue(harness.attachButton(activity).isEnabled)
		assertEquals(0, harness.connector.fileSends)
	}

	@Test fun deniedPermissionNeverLaunchesCamera() {
		shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
		record()
		val request = shadowOf(activity.get()).nextStartedActivityForResult
		assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", request.intent.action)
		activity.get().activityResultRegistry.dispatchResult(
			request.requestCode,
			Activity.RESULT_CANCELED,
			null,
		)
		ShadowLooper.idleMainLooper()
		assertNull(shadowOf(activity.get()).nextStartedActivityForResult)
		assertTrue(captures().isEmpty())
		assertTrue(harness.attachButton(activity).isEnabled)
	}
}
