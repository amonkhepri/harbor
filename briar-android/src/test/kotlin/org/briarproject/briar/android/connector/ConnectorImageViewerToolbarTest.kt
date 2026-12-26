package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.savedstate.SavedStateRegistryController
import com.github.chrisbanes.photoview.PhotoView
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorImageViewerToolbarTest {

	private val application get() = RuntimeEnvironment.getApplication()

	@Test
	fun tapTogglesAcrossRecreationAndAnErrorRestoresTheToolbar() {
		val file = stagedPng()
		val activity = openViewer(file)
		assertToolbar(View.VISIBLE, activity)
		tap(activity)
		assertToolbar(View.GONE, activity)

		val state = ViewModelProvider(activity)[ConnectorImageViewerState::class.java]
		val recreated = openViewer(file, state)
		assertToolbar(View.GONE, recreated)
		tap(recreated)
		assertToolbar(View.VISIBLE, recreated)
		tap(recreated)
		state.image.value = ImageState.Failed
		assertToolbar(View.VISIBLE, recreated)
	}

	@Test
	fun touchExplorationKeepsTheToolbarVisible() {
		val activity = openViewer(stagedPng())
		tap(activity)
		val service = application.getSystemService(Context.ACCESSIBILITY_SERVICE)
		val manager = shadowOf(service as AccessibilityManager)
		manager.setTouchExplorationEnabled(true)
		assertToolbar(View.VISIBLE, activity)
		tap(activity)
		assertToolbar(View.VISIBLE, activity)

		manager.setTouchExplorationEnabled(false)
		assertToolbar(View.GONE, activity)
	}

	private fun assertToolbar(visibility: Int, activity: ConnectorImageViewerActivity) =
		assertEquals(visibility, activity.findViewById<View>(R.id.toolbar).visibility)

	private fun tap(activity: ConnectorImageViewerActivity) {
		val photo = activity.findViewById<PhotoView>(R.id.connectorImageView)
		photo.layout(0, 0, 800, 800)
		val start = SystemClock.uptimeMillis()
		for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
			photo.dispatchTouchEvent(MotionEvent.obtain(start, start, action, 400f, 400f, 0))
		}
		shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
	}

	private fun stagedPng() =
		File(application.cacheDir, "matrix_attachments/toolbar/photo.png").apply {
			parentFile!!.mkdirs()
			val bitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
			outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
		}

	private fun openViewer(
		file: File,
		retained: ConnectorImageViewerState? = null,
	): ConnectorImageViewerActivity {
		Localizer.initialize(application.getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(application, file),
		).get()
		activity.setTheme(R.style.BriarTheme_ActionBarOverlay)
		activity.ioExecutor = Executor { it.run() }
		if (retained != null) {
			val factory = object : ViewModelProvider.Factory {
				@Suppress("UNCHECKED_CAST")
				override fun <T : ViewModel> create(modelClass: Class<T>) = retained as T
			}
			ViewModelProvider(activity, factory)[ConnectorImageViewerState::class.java]
		}
		activity.showViewer(null)
		// Start the lifecycle without onStart(), which needs the Dagger graph.
		val savedState = ComponentActivity::class.java.declaredFields
			.single { it.type == SavedStateRegistryController::class.java }
		savedState.isAccessible = true
		(savedState.get(activity) as SavedStateRegistryController).performRestore(null)
		(activity.lifecycle as LifecycleRegistry).currentState = Lifecycle.State.STARTED
		shadowOf(Looper.getMainLooper()).idle()
		return activity
	}
}
