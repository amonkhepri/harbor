package org.briarproject.briar.android.connector

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.android.Localizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixViewerCopyKeyTest {
	// Robolectric changes cache directories between tests, but FileProvider retains its roots.
	@Before
	@After
	fun resetFileProviderCache() = FileProvider::class.java.getDeclaredField("sCache")
		.apply { isAccessible = true }
		.let { (it.get(null) as MutableMap<*, *>).clear() }

	@Test
	fun ctrlCCopiesOnlyOnInitialPressWithLoadedImage() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		val file = File(app.cacheDir, "matrix_attachments/copy-key/photo.png")
		file.parentFile!!.mkdirs()
		file.writeBytes(byteArrayOf(1, 2, 3))
		val activity = Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(app, file),
		).get()
		activity.ioExecutor = Executor { it.run() }
		val image = ViewModelProvider(activity)[ConnectorImageViewerState::class.java].image
		fun press(repeat: Int = 0, meta: Int = KeyEvent.META_CTRL_ON) = activity.onKeyDown(
			KeyEvent.KEYCODE_C,
			KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C, repeat, meta),
		)

		image.value = ImageState.Loading
		assertFalse(press())
		image.value = ImageState.Failed
		assertFalse(press())
		val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
		image.value = ImageState.Loaded(bitmap, 8, 4, "image/png")
		assertFalse(press(meta = 0))
		assertFalse(press(meta = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON))
		assertNull(clipboard.primaryClip)

		assertTrue(press())
		val clip = clipboard.primaryClip!!
		assertEquals("image/png", clip.description.getMimeType(0))
		val uri = clip.getItemAt(0).uri
		assertEquals("content", uri.scheme)
		assertFalse(press(repeat = 1))
		assertEquals(uri, clipboard.primaryClip!!.getItemAt(0).uri)

		assertTrue(file.delete())
		image.value = ImageState.Failed
		assertFalse(press())
		assertEquals(uri, clipboard.primaryClip!!.getItemAt(0).uri)
	}
}
