package org.briarproject.briar.android.connector

import android.app.Application
import android.graphics.Bitmap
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
}
