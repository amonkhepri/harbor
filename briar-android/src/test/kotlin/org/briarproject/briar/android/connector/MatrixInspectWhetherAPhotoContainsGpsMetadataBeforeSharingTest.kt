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
		assertTrue("EXIF GPS: Present" in labels)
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
		assertUnreadableJpeg("bad-data".toByteArray())
		// IFD0 GPSInfo points beyond the APP1 payload.
		assertUnreadableJpeg(Base64.decode("SUkqAAgAAAABACWIBAABAAAAAAQAAAAAAAA=", Base64.DEFAULT))
	}

	private fun assertUnreadableJpeg(tiff: ByteArray) {
		val file = jpeg()
		val bytes = file.readBytes()
		val app1 = byteArrayOf(-1, -31, 0, (8 + tiff.size).toByte()) +
			"Exif\u0000\u0000".toByteArray() + tiff
		file.writeBytes(bytes.copyOfRange(0, 2) + app1 + bytes.copyOfRange(2, bytes.size))
		val image = requireNotNull(ConnectorImageViewerActivity.decodeImage(file))
		assertEquals(R.string.matrix_gps_unreadable, image.gpsStatus)
	}

	// Synthetic 16x8 lossless images. Robolectric's legacy decoder lacks WebP support.
	private fun status(mime: String, bytes: ByteArray): Int {
		val file = File(app.cacheDir, "matrix-photo")
		file.writeBytes(bytes)
		return ConnectorImageViewerActivity.gpsStatus(ExifInterface(file.path), mime, file)
	}

	@Test
	fun pngExifStatus() {
		fun checkFixture(expected: Int, chunk: String = "") {
			val header = "iVBORw0KGgoAAAANSUhEUgAAABAAAAAICAIAAAB/FOjA"
			val pixels = "AAAADklEQVR4nGNgGAWDAQAAAYgAAfJhrFEAAAAASUVORK5CYII="
			val bytes = listOf(header, chunk, pixels).fold(byteArrayOf()) { data, part ->
				data + Base64.decode(part, Base64.DEFAULT)
			}
			assertEquals(expected, status("image/png", bytes))
		}
		checkFixture(R.string.matrix_gps_absent)
		checkFixture(R.string.matrix_gps_unreadable, "AAAACGVYSWZiYWQtZGF0Yd0DX0M=")
		checkFixture(R.string.matrix_gps_absent, "AAAADmVYSWZJSSoACAAAAAAAAAAAAG/KXEc=")
		checkFixture(R.string.matrix_gps_unreadable, "AAAADmVYSWZJSSoACAAAAAAAAAAAAG7KXEc=")
		// tEXt with a legacy raw EXIF profile.
		checkFixture(
			R.string.matrix_gps_unreadable,
			"AAAAGXRFWHRSYXcgcHJvZmlsZSB0eXBlIGV4aWYAYmFkYH53fg==",
		)
	}

	@Test
	fun webpExifStatus() {
		fun checkFixture(expected: Int, encoded: String) {
			assertEquals(expected, status("image/webp", Base64.decode(encoded, Base64.DEFAULT)))
		}
		// Stripped
		checkFixture(R.string.matrix_gps_absent, "UklGRhoAAABXRUJQVlA4TA4AAAAvD8ABAAcQEf0PRET/Aw==")
		// Invalid TIFF
		checkFixture(
			R.string.matrix_gps_unreadable,
			"UklGRjwAAABXRUJQVlA4WAoAAAAIAAAADwAABwAAVlA4TA4AAAAvD8ABAAcQEf0PRET/A0" +
				"VYSUYIAAAAYmFkLWRhdGE=",
		)
		// Empty directory
		checkFixture(
			R.string.matrix_gps_absent,
			"UklGRkIAAABXRUJQVlA4WAoAAAAIAAAADwAABwAAVlA4TA4AAAAvD8ABAAcQEf0PRET/A0" +
				"VYSUYOAAAASUkqAAgAAAAAAAAAAAA=",
		)
		// GPS pointer outside EXIF
		checkFixture(
			R.string.matrix_gps_unreadable,
			"UklGRk4AAABXRUJQVlA4WAoAAAAIAAAADwAABwAAVlA4TA4AAAAvD8ABAAcQEf0PRET/A0" +
				"VYSUYaAAAASUkqAAgAAAABACWIBAABAAAAAAQAAAAAAAA=",
		)
	}
}
