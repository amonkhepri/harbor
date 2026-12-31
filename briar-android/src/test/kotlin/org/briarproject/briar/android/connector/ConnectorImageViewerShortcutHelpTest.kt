package org.briarproject.briar.android.connector

import android.app.Application
import android.graphics.Bitmap
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import androidx.lifecycle.ViewModelProvider
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24], application = Application::class)
class ConnectorImageViewerShortcutHelpTest {
	@Test
	fun helpListsOnlyShortcutsAvailableForImageState() {
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val file = File(app.cacheDir, "matrix_attachments/help/photo.png")
		file.parentFile!!.mkdirs()
		file.delete()
		val activity = Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(app, file),
		).get()
		activity.setTheme(R.style.BriarTheme_ActionBarOverlay)
		activity.ioExecutor = Executor { }
		activity.showViewer(null)
		val image = ViewModelProvider(activity)[ConnectorImageViewerState::class.java].image
		fun help(): List<Pair<Int, Int>> {
			val groups = mutableListOf<KeyboardShortcutGroup>()
			activity.onProvideKeyboardShortcuts(groups, null, 0)
			if (groups.isEmpty()) return emptyList()
			assertEquals("Image viewer", groups.single().label.toString())
			return groups.single().items.map { it.keycode to it.modifiers }
		}
		val save = KeyEvent.KEYCODE_S to KeyEvent.META_CTRL_ON

		image.value = ImageState.Loading
		assertEquals(emptyList<Pair<Int, Int>>(), help())

		// A failed image can only be saved, and only while its staged file exists.
		image.value = ImageState.Failed
		assertEquals(emptyList<Pair<Int, Int>>(), help())
		file.writeText("synthetic")
		val failed = if (BuildConfig.MATRIX_CONNECTOR_ENABLED) listOf(save) else emptyList()
		assertEquals(failed, help())

		// The observer is inactive here, so set what it would for a loaded image.
		val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
		val state = ImageState.Loaded(bitmap, 8, 4, "image/png")
		image.value = state
		ConnectorImageViewerActivity::class.java.getDeclaredField("loaded")
			.apply { isAccessible = true }
			.set(activity, state)
		val loaded = listOf(
			KeyEvent.KEYCODE_R to 0,
			KeyEvent.KEYCODE_0 to 0,
			KeyEvent.KEYCODE_PLUS to 0,
			KeyEvent.KEYCODE_MINUS to 0,
			KeyEvent.KEYCODE_C to KeyEvent.META_CTRL_ON,
			save,
		)
		assertEquals(if (BuildConfig.MATRIX_CONNECTOR_ENABLED) loaded else emptyList(), help())
	}
}
