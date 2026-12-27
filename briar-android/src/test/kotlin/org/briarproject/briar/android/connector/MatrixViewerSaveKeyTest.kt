package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelProvider
import androidx.savedstate.SavedStateRegistryController
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixViewerSaveKeyTest {
	@Test
	fun ctrlSOpensOnePickerOnlyWhenTheMenuOffersSave() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val file = File(app.cacheDir, "matrix_attachments/save-key/photo.png")
		file.parentFile!!.mkdirs()
		file.writeBytes(byteArrayOf(1, 2, 3))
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
		fun press(repeat: Int = 0, meta: Int = KeyEvent.META_CTRL_ON) = activity.onKeyDown(
			KeyEvent.KEYCODE_S,
			KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_S, repeat, meta),
		)
		fun picker() = shadowOf(activity).nextStartedActivityForResult?.intent
		fun cancel() = activity.onSaveDocumentResult(ActivityResult(0, null))

		image.value = ImageState.Loading
		assertFalse(press())
		assertNull(picker())

		val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
		for (state in listOf(ImageState.Loaded(bitmap, 8, 4, "image/png"), ImageState.Failed)) {
			image.value = state
			assertFalse(press(meta = 0))
			assertFalse(press(meta = KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON))
			assertFalse(press(repeat = 1))
			assertNull(picker())

			assertTrue(press())
			assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker()?.action)
			// A second press while the picker is open is consumed without another picker.
			assertTrue(press())
			assertNull(picker())
			cancel()
		}

		// A failed image with no staged file has no save action.
		assertTrue(file.delete())
		assertFalse(press())
		assertNull(picker())
	}
}
