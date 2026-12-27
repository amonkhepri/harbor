package org.briarproject.briar.android.connector

import android.app.Application
import android.graphics.Bitmap
import android.view.KeyEvent
import android.view.KeyEvent.KEYCODE_0
import android.view.KeyEvent.KEYCODE_R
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
class ConnectorImageViewerKeyTest {
	@Test
	fun shortcutsRequireLoadedImageAndPlainInitialPress() {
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
		assertFalse(press(KEYCODE_R))
		assertFalse(press(KEYCODE_0))
		val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
		image.value = ImageState.Loaded(bitmap, 8, 4, "image/png")
		val photo = activity.findViewById<PhotoView>(R.id.connectorImageView)
		photo.layout(0, 0, 800, 800)
		assertTrue(press(KEYCODE_R))
		photo.setScale(2f, false)
		for (key in listOf(KEYCODE_R, KEYCODE_0)) {
			assertFalse(press(key, repeat = 1))
			assertFalse(press(key, meta = KeyEvent.META_CTRL_ON))
			assertFalse(press(key, meta = KeyEvent.META_SHIFT_ON))
		}
		assertEquals(2f, photo.scale, 0.001f)
		assertTrue(press(KEYCODE_0))
		assertEquals(photo.minimumScale, photo.scale, 0.001f)
		assertEquals(1, (image.value as ImageState.Loaded).quarterTurns)
		val back = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
		val dispatcher = KeyEvent.DispatcherState()
		assertTrue(back.dispatch(activity, dispatcher, activity))
		assertTrue(dispatcher.isTracking(back))

		image.value = ImageState.Failed
		assertFalse(press(KEYCODE_R))
		assertFalse(press(KEYCODE_0))
	}
}
