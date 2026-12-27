package org.briarproject.briar.android.connector

import android.app.Application
import android.graphics.Bitmap
import android.view.ContextThemeWrapper
import androidx.appcompat.widget.Toolbar
import com.github.chrisbanes.photoview.PhotoView
import org.briarproject.briar.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixZoomStepsTest {
	private val context = ContextThemeWrapper(
		RuntimeEnvironment.getApplication(),
		R.style.BriarTheme_ActionBarOverlay,
	)
	private val photo = PhotoView(context).apply { layout(0, 0, 800, 600) }
	private val menu = Toolbar(context).menu
	private val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
	private val zoomIn = R.string.matrix_image_zoom_in
	private val zoomOut = R.string.matrix_image_zoom_out

	private fun step(action: Int, expected: Float) {
		assertTrue(menu.performIdentifierAction(action, 0))
		assertEquals(expected, photo.scale, 0.001f)
	}

	@Test
	fun zoomUsesConfiguredLevelsAndStopsAtBothEnds() {
		photo.showImage(bitmap)
		photo.setScaleLevels(1f, 1.5f, 3f)
		menu.addImageZoom(photo)
		assertEquals(context.getString(zoomIn), menu.findItem(zoomIn).title)
		assertEquals(context.getString(zoomOut), menu.findItem(zoomOut).title)
		step(zoomOut, 1f)
		step(zoomIn, 1.5f)
		step(zoomIn, 3f)
		step(zoomIn, 3f)
		step(zoomOut, 1.5f)
		step(zoomOut, 1f)
		photo.setScale(1.25f, false)
		step(zoomIn, 1.5f)
		photo.setScale(2.5f, false)
		step(zoomOut, 1.5f)
	}

	@Test
	fun roundingNearMediumScaleDoesNotRepeatTheSameStep() {
		photo.showImage(bitmap)
		menu.addImageZoom(photo)
		photo.setScale(1.9999999f, false)
		step(zoomIn, 4f)
		photo.setScale(2.0000002f, false)
		step(zoomOut, 1f)
	}

	@Test
	fun rotationAndFitRestartZoomWithoutUndoingTheTurn() {
		val viewer = ConnectorImageViewerState()
		viewer.image.value = ImageState.Loaded(bitmap, 40, 20, "image/png")
		photo.showImage(bitmap)
		menu.addImageZoom(photo)
		step(zoomIn, 2f)
		viewer.rotateQuarterTurn()
		val rotated = viewer.image.value as ImageState.Loaded
		photo.showImage(rotated.bitmap)
		assertEquals(1f, photo.scale, 0.001f)
		step(zoomIn, 2f)
		photo.fitImage()
		assertEquals(1f, photo.scale, 0.001f)
		step(zoomIn, 2f)
		assertEquals(1, viewer.quarterTurns)
		assertEquals(20, photo.drawable.intrinsicWidth)
	}

	@Test
	fun missingDrawableHidesActionsAndMakesOldClicksHarmless() {
		menu.addImageZoom(photo)
		assertEquals(0, menu.size())
		photo.showImage(bitmap)
		menu.addImageZoom(photo)
		photo.setImageDrawable(null)
		assertFalse(menu.performIdentifierAction(zoomIn, 0))
		assertFalse(menu.performIdentifierAction(zoomOut, 0))
	}
}
