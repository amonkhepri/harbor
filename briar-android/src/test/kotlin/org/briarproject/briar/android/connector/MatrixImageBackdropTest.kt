package org.briarproject.briar.android.connector

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.View
import androidx.appcompat.widget.Toolbar
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.preference.PreferenceManager
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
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
class MatrixImageBackdropTest {
	@get:Rule
	val instantTaskExecutorRule = InstantTaskExecutorRule()

	@Test
	fun restoresExplicitDark() = checkBackdrop(false)

	@Test
	fun restoresExplicitLight() = checkBackdrop(true)

	private fun checkBackdrop(light: Boolean) {
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		PreferenceManager.getDefaultSharedPreferences(app).edit()
			.putBoolean("connector.LIGHT_BACKDROP", light).apply()
		val bitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888)
		val file = File(app.cacheDir, "matrix_attachments/test/photo.png")
		file.parentFile!!.mkdirs()
		file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
		val image = ImageState.Loaded(bitmap, 4, 2, "image/png")
		var state: Bundle? = null

		fun open(mode: String, expected: Int, following: Boolean, toggleTo: Int? = null) {
			RuntimeEnvironment.setQualifiers("+$mode")
			val viewer = Robolectric.buildActivity(
				ConnectorImageViewerActivity::class.java,
				ConnectorImageViewerActivity.intent(app, file),
			).get()
			viewer.setTheme(R.style.BriarTheme_ActionBarOverlay)
			viewer.ioExecutor = Executor { it.run() }
			viewer.showViewer(state)
			val root = viewer.findViewById<View>(R.id.connectorImageRoot)
			assertEquals(expected, (root.background as ColorDrawable).color)
			val menu = viewer.findViewById<Toolbar>(R.id.toolbar).menu
			viewer.addBackdropOptions(menu, image)
			val label = R.string.matrix_image_follow_system
			assertEquals(following, menu.findItem(label).isChecked)
			assertEquals(!following, menu.getItem(0).isEnabled)
			if (toggleTo != null) {
				assertTrue(menu.performIdentifierAction(label, 0))
				assertEquals(toggleTo, (root.background as ColorDrawable).color)
			}
			state = Bundle().also { viewer.saveViewer(it) }
		}

		val fixed = if (light) Color.WHITE else Color.BLACK
		open("night", fixed, false)
		open("notnight", fixed, false, Color.WHITE)
		open("night", Color.BLACK, true)
		open("notnight", Color.WHITE, true, fixed)
		open("night", fixed, false)
	}
}
