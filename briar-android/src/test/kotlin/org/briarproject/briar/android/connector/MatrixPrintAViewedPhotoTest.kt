package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import androidx.appcompat.view.menu.MenuBuilder
import androidx.print.PrintHelper
import org.briarproject.briar.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.eq
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers.getField
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
@LooperMode(LooperMode.Mode.LEGACY)
class MatrixPrintAViewedPhotoTest {
	private val app = RuntimeEnvironment.getApplication()
	private val printer = mock(PrintManager::class.java)
	private val context = object : ContextWrapper(app) {
		override fun getSystemService(name: String): Any? =
			if (name == Context.PRINT_SERVICE) printer else super.getSystemService(name)
	}
	private val menu = MenuBuilder(context)
	private var image: ImageState.Loaded? = null

	private fun photo(width: Int, height: Int) = ImageState.Loaded(
		Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888),
		width,
		height,
		"image/png",
	)

	@Test
	fun unavailableOrUnloadedPhotoCannotStartPrint() {
		val packages = shadowOf(app.packageManager)
		image = photo(30, 20)
		packages.setSystemFeature(PackageManager.FEATURE_PRINTING, false)
		menu.addImagePrint(context) { image }
		assertEquals(0, menu.size())

		packages.setSystemFeature(PackageManager.FEATURE_PRINTING, true)
		image = null
		menu.addImagePrint(context) { image }
		assertEquals(0, menu.size())

		image = photo(30, 20)
		menu.addImagePrint(context) { image }
		image = null
		assertFalse(menu.performItemAction(menu.getItem(0), 0))
		verifyNoInteractions(printer)
	}

	@Test
	fun fitsCurrentBitmapOnOnePageAndCancelsWithoutConsumingPhoto() {
		shadowOf(app.packageManager).setSystemFeature(PackageManager.FEATURE_PRINTING, true)
		image = photo(40, 20)
		menu.addImagePrint(context) { image }
		val portrait = photo(20, 40)
		image = portrait
		assertTrue(menu.performItemAction(menu.getItem(0), 0))

		val adapters = ArgumentCaptor.forClass(PrintDocumentAdapter::class.java)
		val attributes = ArgumentCaptor.forClass(PrintAttributes::class.java)
		verify(printer).print(
			eq(app.getString(R.string.connector_message_photo)),
			adapters.capture(),
			attributes.capture(),
		)
		val adapter = adapters.value
		assertTrue(attributes.value.mediaSize!!.isPortrait)
		// AndroidX keeps the aspect-preserving mode and bitmap private on its adapter.
		assertSame(portrait.bitmap, getField<Bitmap>(adapter, "mBitmap"))
		assertEquals(PrintHelper.SCALE_MODE_FIT, getField<Int>(adapter, "mFittingMode"))
		val layout = mock(PrintDocumentAdapter.LayoutResultCallback::class.java)
		adapter.onLayout(null, attributes.value, CancellationSignal(), layout, Bundle())
		val info = ArgumentCaptor.forClass(PrintDocumentInfo::class.java)
		verify(layout).onLayoutFinished(info.capture(), eq(true))
		assertEquals(1, info.value.pageCount)

		val output = File.createTempFile("photo", ".pdf", app.cacheDir)
		val result = mock(PrintDocumentAdapter.WriteResultCallback::class.java)
		ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_WRITE_ONLY).use {
			adapter.onWrite(
				arrayOf(PageRange.ALL_PAGES),
				it,
				CancellationSignal().apply { cancel() },
				result,
			)
		}
		verify(result).onWriteCancelled()
		adapter.onFinish()
		assertEquals(0L, output.length())
		assertFalse(portrait.bitmap.isRecycled)
	}
}
