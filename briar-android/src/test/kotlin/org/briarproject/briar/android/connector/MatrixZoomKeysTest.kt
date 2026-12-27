package org.briarproject.briar.android.connector

import android.app.Application
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.savedstate.SavedStateRegistryController
import com.github.chrisbanes.photoview.PhotoView
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
class MatrixZoomKeysTest {
	private val zoomInKeys = listOf(
		KeyEvent.KEYCODE_PLUS,
		KeyEvent.KEYCODE_EQUALS,
		KeyEvent.KEYCODE_NUMPAD_ADD,
	)
	private val zoomOutKeys = listOf(KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT)

	@Test
	fun plusAndMinusStepBetweenBoundsOnlyWithAnImageAndPlainPress() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val file = File(app.cacheDir, "matrix_attachments/keys/photo.png")
		val activity = Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(app, file),
		).get()
		activity.setTheme(R.style.BriarTheme_ActionBarOverlay)
		activity.ioExecutor = Executor { }
		activity.showViewer(null)
		// Start observers without the application Dagger graph.
		val saved = ComponentActivity::class.java.declaredFields
			.single { it.type == SavedStateRegistryController::class.java }
		saved.isAccessible = true
		(saved.get(activity) as SavedStateRegistryController).performRestore(null)
		(activity.lifecycle as LifecycleRegistry).currentState = Lifecycle.State.STARTED
		val image = ViewModelProvider(activity)[ConnectorImageViewerState::class.java].image
		fun press(code: Int, repeat: Int = 0, meta: Int = 0) =
			activity.onKeyDown(code, KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, repeat, meta))

		image.value = ImageState.Loading
		for (key in zoomInKeys + zoomOutKeys) assertFalse(press(key))
		val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
		image.value = ImageState.Loaded(bitmap, 8, 4, "image/png")
		val photo = activity.findViewById<PhotoView>(R.id.connectorImageView)
		photo.layout(0, 0, 800, 800)
		fun step(code: Int, expected: Float, meta: Int = 0) {
			assertTrue(press(code, meta = meta))
			assertEquals(expected, photo.scale, 0.001f)
		}

		for (key in zoomInKeys) {
			photo.fitImage()
			step(key, 2f)
			step(key, 4f)
			step(key, 4f)
		}
		for (key in zoomOutKeys) {
			photo.setScale(4f, false)
			step(key, 2f)
			step(key, 1f)
			step(key, 1f)
		}
		// Num Lock is a lock state, not a modifier.
		step(KeyEvent.KEYCODE_NUMPAD_ADD, 2f, KeyEvent.META_NUM_LOCK_ON)
		for (key in zoomInKeys + zoomOutKeys) {
			assertFalse(press(key, repeat = 1))
			assertFalse(press(key, meta = KeyEvent.META_CTRL_ON))
			assertFalse(press(key, meta = KeyEvent.META_SHIFT_ON))
			assertFalse(press(key, meta = KeyEvent.META_ALT_ON))
		}
		assertEquals(2f, photo.scale, 0.001f)

		image.value = ImageState.Failed
		for (key in zoomInKeys + zoomOutKeys) assertFalse(press(key))
	}
}
