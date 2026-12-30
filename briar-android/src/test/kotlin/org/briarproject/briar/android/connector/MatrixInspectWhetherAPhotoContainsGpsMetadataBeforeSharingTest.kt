package org.briarproject.briar.android.connector

import android.app.Application
import android.graphics.Bitmap
import android.util.Base64
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.core.view.descendants
import androidx.exifinterface.media.ExifInterface
import org.briarproject.briar.R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowBitmapFactory
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixInspectWhetherAPhotoContainsGpsMetadataBeforeSharingTest {
	private val app get() = RuntimeEnvironment.getApplication()

	private fun jpeg(): File {
		val dir = File(app.cacheDir, "matrix_attachments/gps").apply { mkdirs() }
		val file = File(dir, "attachment.jpg")
		val bitmap = Bitmap.createBitmap(16, 8, Bitmap.Config.ARGB_8888)
		file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
		return file
	}

	@Test
	fun taggedPhotoShowsOnlyStatusWithoutChangingSource() {
		val file = jpeg()
		ExifInterface(file.path).apply {
			setLatLong(43.125, -112.375)
			saveAttributes()
		}
		val original = file.readBytes()
		val loaded = requireNotNull(ConnectorImageViewerActivity.decodeImage(file))
		val toolbar = Toolbar(ContextThemeWrapper(app, R.style.BriarTheme_ActionBarOverlay))
		toolbar.menu.addImageDetails(toolbar.context, loaded)
		assertTrue(toolbar.menu.performIdentifierAction(toolbar.menu.getItem(0).itemId, 0))
		val dialog = ShadowDialog.getLatestDialog() as AlertDialog
		val labels = dialog.findViewById<android.view.ViewGroup>(android.R.id.content)!!
			.descendants.filterIsInstance<TextView>().map { it.text.toString() }.toList()
		assertTrue("GPS metadata: Present" in labels)
		assertTrue(labels.none { "43.125" in it || "112.375" in it })
		assertArrayEquals(original, file.readBytes())
	}

	@Test
	fun strippedPhotoHasNoGps() {
		val image = requireNotNull(ConnectorImageViewerActivity.decodeImage(jpeg()))
		assertEquals(R.string.matrix_gps_absent, image.gpsStatus)
	}

	@Test
	fun corruptExifWithDecodablePixelsIsUnreadable() {
		ShadowBitmapFactory.setAllowInvalidImageData(false)
		val file = jpeg()
		val bytes = file.readBytes()
		// APP1 with an EXIF signature but an invalid TIFF header.
		val app1 = byteArrayOf(-1, -31, 0, 16) + "Exif\u0000\u0000bad-data".toByteArray()
		file.writeBytes(bytes.copyOfRange(0, 2) + app1 + bytes.copyOfRange(2, bytes.size))
		val image = requireNotNull(ConnectorImageViewerActivity.decodeImage(file))
		assertEquals(R.string.matrix_gps_unreadable, image.gpsStatus)
	}

	// Synthetic 16x8 lossless images. Robolectric's legacy decoder lacks WebP support.
	private fun status(mime: String, encoded: String): Int {
		val file = File(app.cacheDir, "matrix-photo")
		file.writeBytes(Base64.decode(encoded, Base64.DEFAULT))
		return ConnectorImageViewerActivity.gpsStatus(ExifInterface(file.path), mime, file)
	}

	@Test
	fun pngStripped() {
		val result = status(
			"image/png",
			"iVBORw0KGgoAAAANSUhEUgAAABAAAAAICAIAAAB/FOjAAAAADklEQVR4nGNgGAWDAQAA" +
				"AYgAAfJhrFEAAAAASUVORK5CYII=",
		)
		assertEquals(R.string.matrix_gps_absent, result)
	}

	@Test
	fun pngInvalidTiff() {
		val result = status(
			"image/png",
			"iVBORw0KGgoAAAANSUhEUgAAABAAAAAICAIAAAB/FOjAAAAACGVYSWZiYWQtZGF0Yd0D" +
				"X0MAAAAOSURBVHicY2AYBYMBAAABiAAB8mGsUQAAAABJRU5ErkJggg==",
		)
		assertEquals(R.string.matrix_gps_unreadable, result)
	}

	@Test
	fun pngEmptyDirectory() {
		val result = status(
			"image/png",
			"iVBORw0KGgoAAAANSUhEUgAAABAAAAAICAIAAAB/FOjAAAAADmVYSWZJSSoACAAAAAAA" +
				"AAAAAG/KXEcAAAAOSURBVHicY2AYBYMBAAABiAAB8mGsUQAAAABJRU5ErkJggg==",
		)
		assertEquals(R.string.matrix_gps_absent, result)
	}

	@Test
	fun pngBadCrc() {
		val result = status(
			"image/png",
			"iVBORw0KGgoAAAANSUhEUgAAABAAAAAICAIAAAB/FOjAAAAADmVYSWZJSSoACAAAAAAA" +
				"AAAAAG7KXEcAAAAOSURBVHicY2AYBYMBAAABiAAB8mGsUQAAAABJRU5ErkJggg==",
		)
		assertEquals(R.string.matrix_gps_unreadable, result)
	}

	@Test
	fun webpStripped() {
		val result = status(
			"image/webp",
			"UklGRhoAAABXRUJQVlA4TA4AAAAvD8ABAAcQEf0PRET/Aw==",
		)
		assertEquals(R.string.matrix_gps_absent, result)
	}

	@Test
	fun webpInvalidTiff() {
		val result = status(
			"image/webp",
			"UklGRjwAAABXRUJQVlA4WAoAAAAIAAAADwAABwAAVlA4TA4AAAAvD8ABAAcQEf0PRET/" +
				"A0VYSUYIAAAAYmFkLWRhdGE=",
		)
		assertEquals(R.string.matrix_gps_unreadable, result)
	}

	@Test
	fun webpEmptyDirectory() {
		val result = status(
			"image/webp",
			"UklGRkIAAABXRUJQVlA4WAoAAAAIAAAADwAABwAAVlA4TA4AAAAvD8ABAAcQEf0PRET/" +
				"A0VYSUYOAAAASUkqAAgAAAAAAAAAAAA=",
		)
		assertEquals(R.string.matrix_gps_absent, result)
	}

	@Test
	fun webpGpsPointerOutsideExif() {
		val result = status(
			"image/webp",
			"UklGRk4AAABXRUJQVlA4WAoAAAAIAAAADwAABwAAVlA4TA4AAAAvD8ABAAcQEf0PRET/" +
				"A0VYSUYaAAAASUkqAAgAAAABACWIBAABAAAAAAQAAAAAAAA=",
		)
		assertEquals(R.string.matrix_gps_unreadable, result)
	}
}
