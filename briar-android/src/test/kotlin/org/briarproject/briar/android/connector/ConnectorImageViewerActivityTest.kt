package org.briarproject.briar.android.connector

import android.app.Application
import android.graphics.Bitmap
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import androidx.appcompat.widget.Toolbar
import androidx.exifinterface.media.ExifInterface
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.briarproject.briar.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorImageViewerActivityTest {

	@get:Rule
	val instantTaskExecutorRule = InstantTaskExecutorRule()

	private val cacheDir: File get() = RuntimeEnvironment.getApplication().cacheDir

	@Test
	fun stagedImageFileAcceptsOnlyAttachmentStagingFiles() {
		val staged = File(cacheDir, "matrix_attachments/abc/photo.jpg")
		assertEquals(
			staged.canonicalFile,
			ConnectorImageViewerActivity.stagedImageFile(cacheDir, staged.path),
		)
		assertNull(ConnectorImageViewerActivity.stagedImageFile(cacheDir, null))
		assertNull(
			ConnectorImageViewerActivity.stagedImageFile(cacheDir, File(cacheDir, "x.jpg").path),
		)
		assertNull(
			ConnectorImageViewerActivity.stagedImageFile(
				cacheDir,
				File(cacheDir, "matrix_attachments/../secret.jpg").path,
			),
		)
		assertNull(
			ConnectorImageViewerActivity.stagedImageFile(
				cacheDir,
				File(cacheDir, "matrix_attachments").path,
			),
		)
	}

	@Test
	fun sampleSizeBoundsDecodedDimensions() {
		assertEquals(1, ConnectorImageViewerActivity.sampleSize(800, 600, 2048))
		assertEquals(2, ConnectorImageViewerActivity.sampleSize(4096, 1000, 2048))
		assertEquals(4, ConnectorImageViewerActivity.sampleSize(1000, 8000, 2048))
	}

	@Test
	fun rejectedPathFailsWithoutDecoding() {
		val viewer = ConnectorImageViewerState()
		var executed = 0
		viewer.load(null) { executed++ }
		assertSame(ImageState.Failed, viewer.image.value)
		assertEquals(0, executed)
	}

	@Test
	fun missingStagedFileFails() {
		val viewer = ConnectorImageViewerState()
		viewer.load(File(cacheDir, "matrix_attachments/gone/photo.jpg")) { it.run() }
		assertSame(ImageState.Failed, viewer.image.value)
	}

	@Test
	fun corruptStagedFileFails() {
		val dir = File(cacheDir, "matrix_attachments/corrupt").apply { mkdirs() }
		val file = File(dir, "photo.jpg").apply { writeBytes(ByteArray(64) { 0x7f }) }
		val viewer = ConnectorImageViewerState()
		viewer.load(file) { it.run() }
		assertSame(ImageState.Failed, viewer.image.value)
	}

	@Test
	fun loadIsNotRepeatedAcrossRecreation() {
		val viewer = ConnectorImageViewerState()
		val pending = mutableListOf<Runnable>()
		val file = File(cacheDir, "matrix_attachments/gone/photo.jpg")
		viewer.load(file) { pending.add(it) }
		assertSame(ImageState.Loading, viewer.image.value)
		viewer.load(file) { pending.add(it) }
		assertEquals(1, pending.size)
	}

	@Test
	fun viewerLayoutProvidesToolbarForTitleAndUpNavigation() {
		val themed = ContextThemeWrapper(
			RuntimeEnvironment.getApplication(),
			R.style.BriarTheme_ActionBarOverlay,
		)
		val root = LayoutInflater.from(themed).inflate(R.layout.activity_connector_image_viewer, null)
		assertNotNull(root.findViewById<Toolbar>(R.id.toolbar))
	}

	private fun bitmap() = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888)

	@Test
	fun normalOrientationIsUnchanged() {
		val b = bitmap()
		assertSame(b, ConnectorImageViewerActivity.orient(b, ExifInterface.ORIENTATION_NORMAL))
		assertSame(b, ConnectorImageViewerActivity.orient(b, ExifInterface.ORIENTATION_UNDEFINED))
	}

	@Test
	fun rotatedOrientationsSwapDimensions() {
		for (o in listOf(
			ExifInterface.ORIENTATION_ROTATE_90,
			ExifInterface.ORIENTATION_ROTATE_270,
			ExifInterface.ORIENTATION_TRANSPOSE,
			ExifInterface.ORIENTATION_TRANSVERSE,
		)) {
			val r = ConnectorImageViewerActivity.orient(bitmap(), o)
			assertEquals(2, r.width)
			assertEquals(4, r.height)
		}
		val r = ConnectorImageViewerActivity.orient(bitmap(), ExifInterface.ORIENTATION_ROTATE_180)
		assertEquals(4, r.width)
		assertEquals(2, r.height)
	}

	@Test
	fun missingOrCorruptExifReadsAsNormal() {
		val dir = File(cacheDir, "matrix_attachments/exif").apply { mkdirs() }
		val corrupt = File(dir, "bad.jpg").apply { writeBytes(ByteArray(64) { 0x7f }) }
		assertEquals(
			ExifInterface.ORIENTATION_NORMAL,
			ConnectorImageViewerActivity.readOrientation(corrupt),
		)
		assertEquals(
			ExifInterface.ORIENTATION_NORMAL,
			ConnectorImageViewerActivity.readOrientation(File(dir, "gone.jpg")),
		)
	}
}
