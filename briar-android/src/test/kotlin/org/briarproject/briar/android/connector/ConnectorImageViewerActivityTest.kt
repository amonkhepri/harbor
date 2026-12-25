package org.briarproject.briar.android.connector

import android.app.Activity
import android.app.Application
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.text.format.Formatter
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.activity.result.ActivityResult
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.ColorUtils
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.github.chrisbanes.photoview.PhotoView
import com.google.android.material.shape.MaterialShapeDrawable
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowBitmapFactory
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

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
		// Robolectric otherwise creates a placeholder bitmap for arbitrary bytes.
		ShadowBitmapFactory.setAllowInvalidImageData(false)
		val dir = File(cacheDir, "matrix_attachments/corrupt").apply { mkdirs() }
		val file = File(dir, "photo.jpg").apply { writeBytes(ByteArray(64) { 0x7f }) }
		val viewer = ConnectorImageViewerState()
		viewer.load(file) { it.run() }
		assertSame(ImageState.Failed, viewer.image.value)
		val toolbar = viewerLayout().findViewById<Toolbar>(R.id.toolbar)
		val loaded = viewer.image.value as? ImageState.Loaded
		toolbar.menu.addImageRotate(loaded) { viewer.rotateQuarterTurn() }
		toolbar.menu.addImageDetails(toolbar.context, loaded)
		assertEquals(0, toolbar.menu.size())
		viewer.rotateQuarterTurn()
		assertSame(ImageState.Failed, viewer.image.value)
	}

	@Test
	fun detailsShowOriginalBoundsAndDetectedFormatOnRequest() {
		val dir = File(cacheDir, "matrix_attachments/details").apply { mkdirs() }
		for (format in listOf(Bitmap.CompressFormat.JPEG, Bitmap.CompressFormat.PNG)) {
			val file = File(dir, "attachment.bin")
			val source = Bitmap.createBitmap(3200, 128, Bitmap.Config.ARGB_8888)
			file.outputStream().use { assertTrue(source.compress(format, 95, it)) }
			val viewer = ConnectorImageViewerState()
			viewer.load(file) { it.run() }
			val loaded = viewer.image.value as ImageState.Loaded
			assertEquals(1600, loaded.bitmap.width)
			assertEquals(64, loaded.bitmap.height)
			val toolbar = viewerLayout().findViewById<Toolbar>(R.id.toolbar)
			toolbar.menu.addImageDetails(toolbar.context, loaded)
			assertTrue(ShadowDialog.getLatestDialog()?.isShowing != true)
			assertTrue(toolbar.menu.performIdentifierAction(toolbar.menu.getItem(0).itemId, 0))
			val dialog = ShadowDialog.getLatestDialog() as AlertDialog
			val message = dialog.findViewById<android.widget.TextView>(android.R.id.message)
			val size = Formatter.formatFileSize(toolbar.context, file.length())
			val expected = "3200 × 128 px\n${format.name}\nSize: $size"
			assertEquals(expected, message!!.text.toString())
			ShadowToast.reset()
			val copied = copyFrom(dialog)
			assertEquals(expected, copied)
			assertTrue(cacheDir.path !in copied && file.name !in copied)
			assertEquals(
				toolbar.context.getString(R.string.matrix_image_details_copied),
				ShadowToast.getTextOfLatestToast(),
			)
		}
	}

	@Test
	fun copyingDetailsLeavesConfirmationToAndroid13() {
		val toolbar = viewerLayout().findViewById<Toolbar>(R.id.toolbar)
		val image = ImageState.Loaded(bitmap(), 4, 2, "image/png")
		toolbar.menu.addImageDetails(toolbar.context, image, sdkInt = 33)
		assertTrue(toolbar.menu.performIdentifierAction(toolbar.menu.getItem(0).itemId, 0))
		ShadowToast.reset()
		assertEquals("4 × 2 px\nPNG", copyFrom(ShadowDialog.getLatestDialog() as AlertDialog))
		assertNull(ShadowToast.getLatestToast())
	}

	private fun copyFrom(dialog: AlertDialog): String {
		assertTrue(dialog.getButton(AlertDialog.BUTTON_NEUTRAL).performClick())
		shadowOf(Looper.getMainLooper()).idle()
		val clipboard = RuntimeEnvironment.getApplication()
			.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		return clipboard.primaryClip!!.getItemAt(0).text.toString()
	}

	@Test
	@Config(qualifiers = "tr-rTR")
	fun detailsUseInvariantFormatAndFallbackForMissingSubtypes() {
		assertEquals(Locale("tr", "TR"), Locale.getDefault())
		val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
		val toolbar = viewerLayout().findViewById<Toolbar>(R.id.toolbar)
		val context = toolbar.context
		val unknown = context.getString(R.string.matrix_image_unknown_format)
		for (mime in listOf("image/gif", "image/", "image/  ", "gif", "", null)) {
			toolbar.menu.clear()
			toolbar.menu.addImageDetails(context, ImageState.Loaded(bitmap, 1, 1, mime))
			assertTrue(toolbar.menu.performIdentifierAction(toolbar.menu.getItem(0).itemId, 0))
			val dialog = ShadowDialog.getLatestDialog() as AlertDialog
			val message = dialog.findViewById<android.widget.TextView>(android.R.id.message)
			val expected = if (mime == "image/gif") "GIF" else unknown
			assertEquals(
				context.getString(R.string.matrix_image_info, 1, 1, expected),
				message!!.text.toString(),
			)
			dialog.dismiss()
		}
	}

	@Test
	fun executorRejectionFailsWithoutCrashing() {
		val viewer = ConnectorImageViewerState()
		viewer.load(File(cacheDir, "matrix_attachments/photo.jpg")) {
			throw RejectedExecutionException()
		}
		assertSame(ImageState.Failed, viewer.image.value)
	}

	@Test
	fun clearingDuringDecodeRecyclesUndeliveredBitmap() {
		val dir = File(cacheDir, "matrix_attachments/pending").apply { mkdirs() }
		val file = File(dir, "photo.png")
		file.outputStream().use { bitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
		val store = ViewModelStore()
		var decoded: Bitmap? = null
		val viewer = ViewModelProvider(
			store,
			object : ViewModelProvider.Factory {
				@Suppress("UNCHECKED_CAST")
				override fun <T : ViewModel> create(modelClass: Class<T>): T = ConnectorImageViewerState {
					val loaded = ConnectorImageViewerActivity.decodeImage(it)
					decoded = loaded?.bitmap
					store.clear()
					loaded
				} as T
			},
		)[ConnectorImageViewerState::class.java]
		viewer.load(file) { it.run() }
		assertNotNull(decoded)
		assertTrue(decoded!!.isRecycled)
		assertSame(ImageState.Loading, viewer.image.value)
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
		assertNotNull(viewerLayout().findViewById<Toolbar>(R.id.toolbar))
	}

	private fun viewerLayout(): View {
		val themed = ContextThemeWrapper(
			RuntimeEnvironment.getApplication(),
			R.style.BriarTheme_ActionBarOverlay,
		)
		return LayoutInflater.from(themed).inflate(R.layout.activity_connector_image_viewer, null)
	}

	// The default Robolectric shadow records touches without detecting pinches.
	@Implements(ScaleGestureDetector::class)
	class RealScaleGestures

	@Test
	@Config(sdk = [28], shadows = [RealScaleGestures::class])
	fun pinchAndPanUprightImageThenReopenAtFit() {
		val upright = ConnectorImageViewerActivity.orient(
			bitmap(),
			ExifInterface.ORIENTATION_ROTATE_90,
		)
		fun open() = viewerLayout().findViewById<PhotoView>(R.id.connectorImageView).apply {
			layout(0, 0, 800, 800)
			showImage(upright)
		}

		val photo = open()
		assertEquals(400f, photo.displayRect.width(), 0.1f)
		assertEquals(800f, photo.displayRect.height(), 0.1f)
		assertEquals(1f, photo.minimumScale)
		assertEquals(4f, photo.maximumScale)

		var time = 0L
		fun touch(action: Int, vararg xs: Float) {
			val pointers = Array(xs.size) { MotionEvent.PointerProperties().apply { id = it } }
			val coords = Array(xs.size) { index ->
				MotionEvent.PointerCoords().apply {
					x = xs[index]
					y = 400f
				}
			}
			time += 150
			val event = MotionEvent.obtain(
				0L, time, action, xs.size, pointers, coords, 0, 0, 1f, 1f, 0, 0, 0, 0,
			)
			photo.dispatchTouchEvent(event)
			event.recycle()
		}

		val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
		touch(MotionEvent.ACTION_DOWN, 350f)
		touch(MotionEvent.ACTION_POINTER_DOWN or second, 350f, 450f)
		touch(MotionEvent.ACTION_MOVE, 300f, 500f)
		touch(MotionEvent.ACTION_MOVE, 100f, 700f)
		touch(MotionEvent.ACTION_POINTER_UP or second, 100f, 700f)
		touch(MotionEvent.ACTION_UP, 100f)
		assertEquals(3f, photo.scale, 0.01f)

		touch(MotionEvent.ACTION_DOWN, 400f)
		touch(MotionEvent.ACTION_MOVE, 790f)
		assertEquals(0f, photo.displayRect.left, 0.1f)
		touch(MotionEvent.ACTION_MOVE, 10f)
		assertEquals(800f, photo.displayRect.right, 0.1f)
		touch(MotionEvent.ACTION_CANCEL, 10f)

		val toolbar = viewerLayout().findViewById<Toolbar>(R.id.toolbar)
		toolbar.menu.addImageFit(null) { photo.fitImage() }
		assertEquals(0, toolbar.menu.size())
		toolbar.menu.addImageFit(ImageState.Loaded(upright, 2, 4, null)) { photo.fitImage() }
		toolbar.measure(exactly(800), exactly(200))
		toolbar.layout(0, 0, 800, 200)
		val label = toolbar.context.getString(R.string.matrix_image_fit)
		val button = arrayListOf<View>().also {
			toolbar.findViewsWithText(it, label, View.FIND_VIEWS_WITH_TEXT)
		}.single()
		assertEquals(Color.WHITE, (button as TextView).currentTextColor)
		assertTrue(button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null))
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals(1f, photo.scale, 0.01f)
		assertEquals(200f, photo.displayRect.left, 0.1f)
		assertEquals(0f, photo.displayRect.top, 0.1f)
		assertEquals(600f, photo.displayRect.right, 0.1f)
		assertEquals(800f, photo.displayRect.bottom, 0.1f)

		val reopened = open()
		assertEquals(1f, reopened.scale, 0.01f)
		assertEquals(200f, reopened.displayRect.left, 0.1f)
	}

	private fun exactly(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)

	private fun bitmap() = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888)

	@Test
	fun backdropSwitchKeepsZoomAndTransparentPixels() {
		val source = bitmap().apply { setPixel(1, 0, Color.argb(128, 0, 0, 0)) }
		fun pixels() = IntArray(8).also { source.getPixels(it, 0, 4, 0, 0, 4, 2) }
		val original = pixels()
		val layout = viewerLayout()
		val photo = layout.findViewById<PhotoView>(R.id.connectorImageView).apply {
			layout(0, 0, 800, 800)
			showImage(source)
			setScale(2f, false)
		}
		val zoomed = photo.displayRect.let { listOf(it.left, it.top, it.right, it.bottom) }
		val toolbar = layout.findViewById<Toolbar>(R.id.toolbar)
		var backdrop = false
		toolbar.menu.addImageBackdrop(null, false) {}
		assertEquals(0, toolbar.menu.size())

		for (light in listOf(true, false)) {
			toolbar.menu.clear()
			val loaded = ImageState.Loaded(source, 4, 2, "image/png")
			toolbar.menu.addImageBackdrop(loaded, backdrop) {
				backdrop = !backdrop
				layout.showBackdrop(backdrop)
			}
			val item = toolbar.menu.getItem(0)
			assertEquals(!light, item.isChecked)
			assertTrue(toolbar.menu.performIdentifierAction(item.itemId, 0))

			val expected = if (light) Color.WHITE else Color.BLACK
			assertEquals(expected, (layout.background as ColorDrawable).color)
			assertEquals(2f, photo.scale, 0.01f)
			val rect = photo.displayRect
			assertEquals(zoomed, listOf(rect.left, rect.top, rect.right, rect.bottom))
			assertSame(source, (photo.drawable as BitmapDrawable).bitmap)
			assertArrayEquals(original, pixels())
		}
	}

	@Test
	fun backdropChoiceIsKeptForLaterViewersAndRecreation() {
		val file = stagedPng("backdrop")
		fun assertBackdrop(light: Boolean, activity: ConnectorImageViewerActivity) {
			assertEquals(light, activity.lightBackdrop)
			val root = activity.findViewById<View>(R.id.connectorImageRoot)
			val expected = if (light) Color.WHITE else Color.BLACK
			assertEquals(expected, (root.background as ColorDrawable).color)
		}

		val (first, _) = openViewer(file, null)
		assertBackdrop(false, first)
		for (light in listOf(true, false)) {
			val (chooser, _) = openViewer(file, null)
			chooser.toggleBackdrop()
			assertBackdrop(light, chooser)

			assertBackdrop(light, openViewer(stagedPng("other"), null).first)
			val saved = Bundle().also { chooser.saveViewer(it) }
			assertBackdrop(light, openViewer(file, saved).first)
		}
	}

	@Test
	fun toolbarStaysReadableOverLightBackdrop() {
		val toolbar = viewerLayout().findViewById<Toolbar>(R.id.toolbar)
		val scrim = (toolbar.background as MaterialShapeDrawable).fillColor!!.defaultColor
		val bar = ColorUtils.compositeColors(scrim, Color.WHITE)
		// The title, up arrow and menu controls are all white.
		assertTrue(ColorUtils.calculateContrast(Color.WHITE, bar) >= 4.5)
	}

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

	@Test
	fun manualQuarterTurnsResetOnReopenAndPreserveBytes() {
		val file = File(cacheDir, "matrix_attachments/rotate/sideways.jpg").apply {
			parentFile!!.mkdirs()
			outputStream().use { assertTrue(bitmap().compress(Bitmap.CompressFormat.JPEG, 95, it)) }
		}
		ExifInterface(file.path).apply {
			setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
			saveAttributes()
		}
		val originalBytes = file.readBytes()
		val layout = viewerLayout()
		val toolbar = layout.findViewById<Toolbar>(R.id.toolbar)
		val photo = layout.findViewById<PhotoView>(R.id.connectorImageView).apply {
			layout(0, 0, 800, 800)
		}
		fun assertOrientation(state: ImageState.Loaded, turns: Int) {
			val sideways = turns % 2 == 1
			assertEquals(turns, state.quarterTurns)
			assertEquals(if (sideways) 4 else 2, state.bitmap.width)
			assertEquals(if (sideways) 2 else 4, state.bitmap.height)
			photo.showImage(state.bitmap)
			assertEquals(if (sideways) 800f else 400f, photo.displayRect.width(), 0.1f)
			assertEquals(if (sideways) 400f else 800f, photo.displayRect.height(), 0.1f)
		}
		val viewer = ConnectorImageViewerState().apply { load(file) { it.run() } }
		val initial = viewer.image.value as ImageState.Loaded
		assertOrientation(initial, 0)
		toolbar.menu.addImageRotate(initial) { viewer.rotateQuarterTurn() }
		val rotateId = toolbar.menu.getItem(0).itemId
		for (step in 1..5) {
			assertTrue(toolbar.menu.performIdentifierAction(rotateId, 0))
			assertOrientation(viewer.image.value as ImageState.Loaded, step % 4)
		}
		val fresh = ConnectorImageViewerState().apply { load(file) { it.run() } }
			.image.value as ImageState.Loaded
		assertOrientation(fresh, 0)
		assertArrayEquals(originalBytes, file.readBytes())
	}

	@Test
	fun savedQuarterTurnsAreReappliedByAFreshViewer() {
		val file = File(cacheDir, "matrix_attachments/restore/photo.png").apply {
			parentFile!!.mkdirs()
			outputStream().use { assertTrue(bitmap().compress(Bitmap.CompressFormat.PNG, 100, it)) }
		}
		val originalBytes = file.readBytes()
		for (turns in 0..3) {
			val first = openViewer(file, null)
			repeat(turns) { first.second.rotateQuarterTurn() }
			val saved = Bundle().also { first.first.saveViewer(it) }

			// A recreation that is saved again before decoding finishes keeps the rotation.
			val pending = mutableListOf<Runnable>()
			val loading = openViewer(file, saved) { pending.add(it) }
			val savedWhileLoading = Bundle().also { loading.first.saveViewer(it) }

			val (_, viewer) = openViewer(file, savedWhileLoading)
			val restored = viewer.image.value as ImageState.Loaded
			val sideways = turns % 2 == 1
			assertEquals(turns, restored.quarterTurns)
			assertEquals(if (sideways) 2 else 4, restored.bitmap.width)
			assertEquals(if (sideways) 4 else 2, restored.bitmap.height)

			val toolbar = viewerLayout().findViewById<Toolbar>(R.id.toolbar)
			toolbar.menu.addImageDetails(toolbar.context, restored)
			assertTrue(toolbar.menu.performIdentifierAction(toolbar.menu.getItem(0).itemId, 0))
			val rotation = if (turns == 0) "" else "\nRotation: ${turns * 90}°"
			val size = Formatter.formatFileSize(toolbar.context, file.length())
			assertEquals(
				"4 × 2 px\nPNG$rotation\nSize: $size",
				copyFrom(ShadowDialog.getLatestDialog() as AlertDialog),
			)
		}
		assertArrayEquals(originalBytes, file.readBytes())
	}

	private val destination = Uri.parse("content://synthetic/copy.png")
	private val resolver = Mockito.mock(ContentResolver::class.java)

	private fun picked(code: Int = Activity.RESULT_OK) =
		ActivityResult(code, Intent().setData(destination))

	private fun stagedPng(folder: String, name: String = "photo.png") =
		File(cacheDir, "matrix_attachments/$folder/$name").apply {
			parentFile!!.mkdirs()
			outputStream().use { assertTrue(bitmap().compress(Bitmap.CompressFormat.PNG, 100, it)) }
		}

	private fun outputTo(stream: OutputStream) =
		Mockito.`when`(resolver.openOutputStream(destination, "wt")).thenReturn(stream)

	private fun resultOf(activity: ConnectorImageViewerActivity) =
		ViewModelProvider(activity)[ConnectorSaveFileState::class.java].result.value

	private fun assertFeedback(activity: ConnectorImageViewerActivity, expected: Int) {
		shadowOf(Looper.getMainLooper()).idle()
		ShadowToast.reset()
		activity.onSaveResult(resultOf(activity))
		assertEquals(activity.getString(expected), ShadowToast.getTextOfLatestToast())
		assertNull(resultOf(activity))
	}

	@Test
	fun saveCopyWritesStagedBytesWithoutRotationAcrossRecreation() {
		val file = stagedPng("save")
		val (first, viewer) = openViewer(file, null)
		viewer.rotateQuarterTurn()
		val toolbar = viewerLayout().findViewById<Toolbar>(R.id.toolbar)
		toolbar.menu.addImageSave(ImageState.Loading, file, first::saveCopy)
		assertEquals(0, toolbar.menu.size())
		val saved = Bundle().also { first.saveViewer(it) }

		val (recreated, _) = openViewer(file, saved)
		val output = ByteArrayOutputStream()
		outputTo(output)
		recreated.saveResolver = resolver
		recreated.onSaveDocumentResult(picked())

		assertArrayEquals(file.readBytes(), output.toByteArray())
		assertFeedback(recreated, R.string.connector_file_saved)
	}

	@Test
	fun saveMenuLaunchesCreateDocumentOnceAndCancelWritesNothing() {
		val (activity, viewer) = openViewer(
			stagedPng("cancel", "${UUID.randomUUID()}_photo.png"),
			null,
		)
		val toolbar = viewerLayout().findViewById<Toolbar>(R.id.toolbar)
		toolbar.menu.addImageSave(viewer.image.value, null, activity::saveCopy)
		val item = toolbar.menu.getItem(0)
		assertEquals(activity.getString(R.string.connector_file_save_copy), item.title)
		activity.saveResolver = resolver

		assertTrue(toolbar.menu.performIdentifierAction(item.itemId, 0))
		val picker = shadowOf(activity).nextStartedActivityForResult.intent
		assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
		assertEquals("image/png", picker.type)
		assertEquals("photo.png", picker.getStringExtra(Intent.EXTRA_TITLE))
		assertTrue(toolbar.menu.performIdentifierAction(item.itemId, 0))
		assertNull(shadowOf(activity).nextStartedActivityForResult)
		activity.onSaveDocumentResult(picked(Activity.RESULT_CANCELED))

		Mockito.verifyNoInteractions(resolver)
		assertNull(resultOf(activity))
	}

	@Test
	fun saveCopyReportsMissingSourceAndWriteFailureAfterRecreation() {
		val failing = stagedPng("failure")
		val (failed, _) = openViewer(failing, null)
		outputTo(object : OutputStream() {
			override fun write(b: Int) = throw IOException("synthetic")
		})
		failed.saveResolver = resolver
		failed.onSaveDocumentResult(picked())
		assertFeedback(failed, R.string.connector_file_save_failed)

		val gone = stagedPng("missing")
		val (missing, _) = openViewer(gone, null)
		assertTrue(gone.delete())
		missing.saveResolver = resolver
		missing.onSaveDocumentResult(picked())
		assertFeedback(missing, R.string.connector_file_save_missing)
	}

	@Test
	fun saveCopyNeverReadsOutsideTheAttachmentDirectory() {
		val outside = File(cacheDir, "outside.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
		val (activity, _) = openViewer(outside, null)
		activity.saveResolver = resolver

		activity.onSaveDocumentResult(picked())

		Mockito.verifyNoInteractions(resolver)
		assertFeedback(activity, R.string.connector_file_save_missing)
	}

	@Test
	fun undecodableStagedImageCanStillBeSaved() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		// Robolectric otherwise creates a placeholder bitmap for arbitrary bytes.
		ShadowBitmapFactory.setAllowInvalidImageData(false)
		val file = File(cacheDir, "matrix_attachments/broken/${UUID.randomUUID()}_photo.jpg")
		file.parentFile!!.mkdirs()
		file.writeBytes(ByteArray(64) { 0x7f })
		val (activity, viewer) = openViewer(file, null)
		assertSame(ImageState.Failed, viewer.image.value)
		val menu = viewerLayout().findViewById<Toolbar>(R.id.toolbar).menu
		activity.onCreateOptionsMenu(menu)

		assertEquals(1, menu.size())
		val item = menu.getItem(0)
		assertEquals(activity.getString(R.string.connector_file_save_copy), item.title)
		assertTrue(menu.performIdentifierAction(item.itemId, 0))
		val picker = shadowOf(activity).nextStartedActivityForResult.intent
		assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
		assertEquals("photo.jpg", picker.getStringExtra(Intent.EXTRA_TITLE))
		val output = ByteArrayOutputStream()
		outputTo(output)
		activity.saveResolver = resolver
		activity.onSaveDocumentResult(picked())

		assertArrayEquals(file.readBytes(), output.toByteArray())
		assertFeedback(activity, R.string.connector_file_saved)
	}

	@Test
	fun failedViewerWithoutAStagedFileOffersNoActions() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val outside = File(cacheDir, "outside.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
		val missing = File(cacheDir, "matrix_attachments/broken/gone.jpg")
		for (file in listOf(missing, outside)) {
			val (activity, viewer) = openViewer(file, null)
			assertSame(ImageState.Failed, viewer.image.value)
			val menu = viewerLayout().findViewById<Toolbar>(R.id.toolbar).menu
			activity.onCreateOptionsMenu(menu)
			assertEquals(0, menu.size())
		}
	}

	@Test
	fun toolbarShowsSanitizedAttachmentNameAcrossRecreation() {
		val generic = RuntimeEnvironment.getApplication().getString(R.string.connector_message_photo)
		val prefix = "${UUID.randomUUID()}_"
		val cases = mapOf(
			"holiday.png" to "holiday.png",
			"${prefix}holiday.png" to "holiday.png",
			"${prefix}holi\u0001day\n\u202E.png" to "holiday.png",
			prefix to generic,
			"$prefix   " to generic,
			"$prefix\u0001\u202E\u200B" to generic,
		)
		for ((staged, expected) in cases) {
			val file = File(cacheDir, "matrix_attachments/title/$staged")
			val (first, _) = openViewer(file, null)
			assertEquals(expected, first.findViewById<Toolbar>(R.id.toolbar).title.toString())
			val saved = Bundle().also { first.saveViewer(it) }
			val (recreated, _) = openViewer(file, saved)
			assertEquals(expected, recreated.findViewById<Toolbar>(R.id.toolbar).title.toString())
		}
	}

	private fun openViewer(
		file: File,
		state: Bundle?,
		executor: (Runnable) -> Unit = { it.run() },
	): Pair<ConnectorImageViewerActivity, ConnectorImageViewerState> {
		val application = RuntimeEnvironment.getApplication()
		Localizer.initialize(application.getSharedPreferences("test", 0))
		// Shows the viewer without `onCreate()`, which needs the application's Dagger graph.
		val activity = Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(application, file),
		).get()
		activity.setTheme(R.style.BriarTheme_ActionBarOverlay)
		activity.ioExecutor = Executor(executor)
		activity.showViewer(state)
		return activity to ViewModelProvider(activity)[ConnectorImageViewerState::class.java]
	}
}
