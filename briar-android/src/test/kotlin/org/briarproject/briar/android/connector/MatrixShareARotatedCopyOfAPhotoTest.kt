package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.webkit.MimeTypeMap
import androidx.appcompat.view.menu.MenuBuilder
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.UUID
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixShareARotatedCopyOfAPhotoTest {
	@get:Rule
	val instantTaskExecutorRule = InstantTaskExecutorRule()
	private val app get() = RuntimeEnvironment.getApplication()
	private val queued = mutableListOf<Runnable>()

	@Before
	fun setUp() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		Localizer.initialize(app.getSharedPreferences("test", 0))
		shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypMapping("png", "image/png")
		resetFileProviderCache()
	}

	@After
	fun resetFileProviderCache() = FileProvider::class.java.getDeclaredField("sCache")
		.apply { isAccessible = true }
		.let { (it.get(null) as MutableMap<*, *>).clear() }

	@Test
	fun sharesRotatedPixelsAsPngAndKeepsTheOriginal() {
		val file = stagedPng()
		val original = file.readBytes()
		val activity = openViewer(file)
		assertNull(menu(activity).findItem(R.string.matrix_image_share_rotated))

		rotate(activity)
		// Legacy Robolectric drops pixels in matrix transforms, so paint the turned bitmap.
		val viewer = ViewModelProvider(activity)[ConnectorImageViewerState::class.java]
		val turned = (viewer.image.value as ImageState.Loaded).bitmap
		assertEquals(1 to 2, turned.width to turned.height)
		turned.setPixel(0, 0, Color.RED)
		turned.setPixel(0, 1, Color.BLUE)
		share(activity)

		val chooser = shadowOf(activity).nextStartedActivity
		@Suppress("DEPRECATION")
		val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(Intent.ACTION_SEND, send.action)
		assertEquals("image/png", send.type)
		assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
		assertEquals(0, send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
		@Suppress("DEPRECATION")
		val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
		assertEquals("photo-rotated.png", uri.lastPathSegment)
		val copy = copyOf(file)
		assertEquals(listOf(copy.name), copy.parentFile!!.list()!!.toList())
		val bitmap = BitmapFactory.decodeFile(copy.path)
		assertEquals(1 to 2, bitmap.width to bitmap.height)
		assertEquals(Color.RED, bitmap.getPixel(0, 0))
		assertEquals(Color.BLUE, bitmap.getPixel(0, 1))
		assertArrayEquals(original, file.readBytes())
	}

	@Test
	fun cancelledShareStartsNothingAndKeepsTheOriginal() {
		val file = stagedPng()
		val original = file.readBytes()
		val activity = openViewer(file)
		rotate(activity)
		activity.ioExecutor = Executor { queued.add(it) }
		share(activity)
		activity.finish()

		queued.single().run()
		shadowOf(Looper.getMainLooper()).idle()

		assertNull(shadowOf(activity).nextStartedActivity)
		assertArrayEquals(original, file.readBytes())
	}

	@Test
	fun removedDownloadIsNotRecreated() {
		val file = stagedPng()
		val activity = openViewer(file)
		rotate(activity)
		activity.ioExecutor = Executor { queued.add(it) }
		share(activity)
		assertTrue(file.parentFile!!.deleteRecursively())

		queued.single().run()
		shadowOf(Looper.getMainLooper()).idle()

		assertNull(shadowOf(activity).nextStartedActivity)
		assertFalse(file.parentFile!!.exists())
		assertEquals(
			app.getString(R.string.error_start_activity),
			ShadowToast.getTextOfLatestToast(),
		)
	}

	private fun rotate(activity: ConnectorImageViewerActivity) =
		ViewModelProvider(activity)[ConnectorImageViewerState::class.java].rotateQuarterTurn()

	private fun share(activity: ConnectorImageViewerActivity) {
		assertTrue(
			menu(activity).performIdentifierAction(R.string.matrix_image_share_rotated, 0),
		)
		shadowOf(Looper.getMainLooper()).idle()
	}

	private fun menu(activity: ConnectorImageViewerActivity) =
		MenuBuilder(activity).also { activity.onCreateOptionsMenu(it) }

	private fun copyOf(file: File) = File(file.parentFile, "rotated/photo-rotated.png")

	private fun stagedPng() = File(
		app.cacheDir,
		"matrix_attachments/${UUID.randomUUID()}/${UUID.randomUUID()}_photo.png",
	).apply {
		parentFile!!.mkdirs()
		val bitmap = Bitmap.createBitmap(2, 1, Bitmap.Config.ARGB_8888)
		outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
	}

	/** Shows the viewer without `onCreate()`, which needs the application's Dagger graph. */
	private fun openViewer(file: File): ConnectorImageViewerActivity {
		val activity = Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(app, file),
		).get()
		activity.setTheme(R.style.BriarTheme_ActionBarOverlay)
		activity.ioExecutor = Executor { it.run() }
		activity.showViewer(null)
		return activity
	}
}
