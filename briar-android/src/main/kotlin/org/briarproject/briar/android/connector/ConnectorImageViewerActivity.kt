package org.briarproject.briar.android.connector

import android.app.WallpaperManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.webkit.MimeTypeMap
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.preference.PreferenceManager
import androidx.print.PrintHelper
import com.github.chrisbanes.photoview.PhotoView
import org.briarproject.bramble.api.lifecycle.IoExecutor
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.activity.ActivityComponent
import org.briarproject.briar.android.activity.BriarActivity
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executor
import java.util.zip.CRC32
import javax.inject.Inject

private const val WALLPAPER_EXTENSION = "wallpaperExtension"

// WallpaperManager checks the provider MIME type. Keep the grant tied to the original
// download so removing it also removes the bytes available to the cropper.
class ConnectorFileProvider : FileProvider() {
	override fun getType(uri: Uri): String {
		val original = super.getType(uri) ?: "application/octet-stream"
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED || original.startsWith("image/")) return original
		val extension = uri.getQueryParameter(WALLPAPER_EXTENSION) ?: return original
		return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
			?.takeIf { it.startsWith("image/") } ?: original
	}
}

/**
 * Shows a downloaded connector image full screen (MX-056). The image file is owned by the
 * conversation's attachment staging directory; this screen only reads it, and copies it elsewhere
 * only to a document the user picks (MX-275).
 */
class ConnectorImageViewerActivity : BriarActivity() {

	companion object {
		internal const val EXTRA_IMAGE_PATH = "connector.IMAGE_PATH"
		internal const val MAX_IMAGE_DIMENSION = 2048
		internal const val ROTATED_DIR_NAME = "rotated"
		private const val STATE_QUARTER_TURNS = "connector.QUARTER_TURNS"
		private const val PREF_FOLLOW_SYSTEM = "connector.FOLLOW_SYSTEM_BACKDROP"
		private const val PREF_LIGHT_BACKDROP = "connector.LIGHT_BACKDROP"

		/** The downloader stages each attachment as `<random UUID>_<name>`. */
		private val STAGING_PREFIX =
			Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}_")

		internal fun intent(context: Context, file: File): Intent =
			Intent(context, ConnectorImageViewerActivity::class.java)
				.putExtra(EXTRA_IMAGE_PATH, file.absolutePath)

		/** Only files staged under the conversation attachment directory may be displayed. */
		internal fun stagedImageFile(cacheDir: File, path: String?): File? {
			if (path.isNullOrEmpty()) return null
			return try {
				val root = File(cacheDir, ConnectorConversationActivity.ATTACHMENTS_DIR_NAME)
					.canonicalFile
				val file = File(path).canonicalFile
				if (file.path.startsWith(root.path + File.separator)) file else null
			} catch (e: IOException) {
				null
			}
		}

		internal fun sampleSize(width: Int, height: Int, maxDimension: Int): Int {
			var sample = 1
			while (width / sample > maxDimension || height / sample > maxDimension) sample *= 2
			return sample
		}

		private val pngTextTypes = setOf(0x74455874, 0x7A545874, 0x69545874) // tEXt, zTXt, iTXt
		private val gpsTags = listOf(
			ExifInterface.TAG_GPS_LATITUDE,
			ExifInterface.TAG_GPS_LONGITUDE,
			ExifInterface.TAG_GPS_LATITUDE_REF,
			ExifInterface.TAG_GPS_LONGITUDE_REF,
			ExifInterface.TAG_GPS_ALTITUDE,
			ExifInterface.TAG_GPS_ALTITUDE_REF,
			ExifInterface.TAG_GPS_DEST_LATITUDE,
			ExifInterface.TAG_GPS_DEST_LONGITUDE,
			ExifInterface.TAG_GPS_DEST_LATITUDE_REF,
			ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
			ExifInterface.TAG_GPS_TIMESTAMP,
			ExifInterface.TAG_GPS_DATESTAMP,
			ExifInterface.TAG_GPS_VERSION_ID,
			ExifInterface.TAG_GPS_SATELLITES,
			ExifInterface.TAG_GPS_STATUS,
			ExifInterface.TAG_GPS_MEASURE_MODE,
			ExifInterface.TAG_GPS_DOP,
			ExifInterface.TAG_GPS_SPEED_REF,
			ExifInterface.TAG_GPS_SPEED,
			ExifInterface.TAG_GPS_TRACK_REF,
			ExifInterface.TAG_GPS_TRACK,
			ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
			ExifInterface.TAG_GPS_IMG_DIRECTION,
			ExifInterface.TAG_GPS_MAP_DATUM,
			ExifInterface.TAG_GPS_DEST_BEARING_REF,
			ExifInterface.TAG_GPS_DEST_BEARING,
			ExifInterface.TAG_GPS_DEST_DISTANCE_REF,
			ExifInterface.TAG_GPS_DEST_DISTANCE,
			ExifInterface.TAG_GPS_PROCESSING_METHOD,
			ExifInterface.TAG_GPS_AREA_INFORMATION,
			ExifInterface.TAG_GPS_DIFFERENTIAL,
			ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
		)

		private fun readExif(file: File): ExifInterface? = try {
			ExifInterface(file.path)
		} catch (e: IOException) {
			null
		} catch (e: RuntimeException) {
			null
		}

		internal fun readOrientation(file: File) = orientation(readExif(file))

		private fun orientation(exif: ExifInterface?): Int {
			val normal = ExifInterface.ORIENTATION_NORMAL
			val value = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, normal)
			return value?.takeIf { it in normal..ExifInterface.ORIENTATION_ROTATE_270 } ?: normal
		}

		internal fun gpsStatus(exif: ExifInterface?, mimeType: String?, file: File): Int {
			if (exif == null) return R.string.matrix_gps_unreadable
			// Even a partial GPS record matters. Never convert tag values to coordinates.
			if (gpsTags.any(exif::hasAttribute)) return R.string.matrix_gps_present
			val readable = mimeType != null && confirmsNoGps(file, mimeType)
			return if (readable) R.string.matrix_gps_absent else R.string.matrix_gps_unreadable
		}

		// AndroidX can silently skip a broken EXIF chunk. Walk chunk boundaries without
		// reading pixels, and only trust an EXIF directory with no GPS pointer.
		private fun confirmsNoGps(file: File, mime: String): Boolean = try {
			RandomAccessFile(file, "r").use { input ->
				if (mime == "image/jpeg") return jpegExcludesGps(input)
				val png = mime == "image/png"
				if (!png && mime != "image/webp") return false
				val end = input.length()
				if (png) {
					if (input.readLong() != 0x89504E470D0A1A0AuL.toLong()) return false
				} else {
					if (input.readInt() != 0x52494646) return false // RIFF
					if (Integer.reverseBytes(input.readInt()) + 8L != end) return false
					if (input.readInt() != 0x57454250) return false // WEBP
				}
				var chunks = 0
				while (input.filePointer < end) {
					if (++chunks > 16384) return false
					val first = input.readInt()
					val second = input.readInt()
					val size = if (png) first else Integer.reverseBytes(second)
					val type = if (png) second else first
					val next = input.filePointer + size + (if (png) 4 else size % 2)
					if (size < 0 || next > end) return false
					if (png && type == 0x49454E44) return size == 0 && next == end // IEND
					// PNG text keywords are uncompressed even for zTXt and iTXt.
					if (png && type in pngTextTypes) {
						val prefix = ByteArray(minOf(size, 21))
						input.readFully(prefix)
						val key = String(prefix, Charsets.US_ASCII).lowercase()
						if (key == "raw profile type exif" || key == "raw profile type app1") return false
					}
					if (type == (if (png) 0x65584966 else 0x45584946)) { // eXIf or EXIF
						if (size !in 14..1048576) return false
						val data = ByteArray(size)
						input.readFully(data)
						if (png) {
							val crc = CRC32()
							crc.update("eXIf".toByteArray())
							crc.update(data)
							if (crc.value.toInt() != input.readInt()) return false
						}
						if (!directoryExcludesGps(ByteBuffer.wrap(data))) return false
					}
					input.seek(next)
				}
				!png
			}
		} catch (e: IOException) {
			false
		}

		private fun jpegExcludesGps(input: RandomAccessFile): Boolean {
			if (input.readUnsignedShort() != 0xffd8) return false
			repeat(16384) {
				val marker = input.readUnsignedShort()
				if (marker == 0xffda) return true // Start of compressed scan
				if (marker !in 0xffc0..0xfffe || marker in 0xffd0..0xffd9) return false
				val size = input.readUnsignedShort() - 2
				if (size < 0) return false
				val next = input.filePointer + size
				if (marker == 0xffe1 && size >= 4 && input.readInt() == 0x45786966) { // Exif
					if (size < 20 || input.readUnsignedShort() != 0) return false
					val data = ByteArray(size - 6)
					input.readFully(data)
					if (!directoryExcludesGps(ByteBuffer.wrap(data))) return false
				}
				input.seek(next)
			}
			return false
		}

		private fun directoryExcludesGps(tiff: ByteBuffer): Boolean {
			when (tiff.short.toInt()) {
				0x4949 -> tiff.order(ByteOrder.LITTLE_ENDIAN)
				0x4D4D -> tiff.order(ByteOrder.BIG_ENDIAN)
				else -> return false
			}
			if (tiff.short.toInt() != 42) return false
			val offset = tiff.int
			if (offset !in 8..tiff.limit() - 6) return false
			val entries = tiff.getShort(offset).toInt() and 0xffff
			if (offset + 6 + entries * 12 > tiff.limit()) return false
			return (0 until entries).none {
				(tiff.getShort(offset + 2 + it * 12).toInt() and 0xffff) == 0x8825
			}
		}

		/** Rotates/flips the bitmap to upright for the EXIF orientation; unknown values are unchanged. */
		internal fun orient(bitmap: Bitmap, orientation: Int, recycle: Boolean = true): Bitmap {
			val matrix = Matrix()
			when (orientation) {
				ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
				ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
				ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
				ExifInterface.ORIENTATION_TRANSPOSE -> {
					matrix.postRotate(90f)
					matrix.postScale(-1f, 1f)
				}
				ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
				ExifInterface.ORIENTATION_TRANSVERSE -> {
					matrix.postRotate(270f)
					matrix.postScale(-1f, 1f)
				}
				ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
				else -> return bitmap
			}
			val result = Bitmap.createBitmap(
				bitmap,
				0,
				0,
				bitmap.width,
				bitmap.height,
				matrix,
				true,
			)
			if (recycle && result !== bitmap) bitmap.recycle()
			return result
		}

		internal fun decodeImage(
			file: File,
			maxDimension: Int = MAX_IMAGE_DIMENSION,
		): ImageState.Loaded? {
			if (!file.isFile) return null
			return try {
				val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
				file.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
				if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
				val options = BitmapFactory.Options().apply {
					inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
				}
				val decoded = BitmapFactory.decodeFile(file.path, options) ?: return null
				val exif = readExif(file)
				ImageState.Loaded(
					orient(decoded, orientation(exif)),
					bounds.outWidth,
					bounds.outHeight,
					bounds.outMimeType,
					gpsStatus = gpsStatus(exif, bounds.outMimeType, file),
					fileSize = file.length().takeIf { it > 0 },
				)
			} catch (e: IOException) {
				null
			} catch (e: OutOfMemoryError) {
				null
			} catch (e: RuntimeException) {
				null
			}
		}
	}

	@Inject
	@field:IoExecutor
	lateinit var ioExecutor: Executor

	override fun injectActivity(component: ActivityComponent) {
		component.inject(this)
	}

	private val viewer by lazy {
		ViewModelProvider(this)[ConnectorImageViewerState::class.java]
	}
	private var loaded: ImageState.Loaded? = null

	/** The default preferences are cleared when the account is deleted. */
	private val preferences by lazy { PreferenceManager.getDefaultSharedPreferences(this) }
	private val followsSystem: Boolean
		get() = preferences.getBoolean(PREF_FOLLOW_SYSTEM, false)
	private val fixedLight: Boolean
		get() = preferences.getBoolean(PREF_LIGHT_BACKDROP, false)
	internal val lightBackdrop: Boolean
		get() {
			if (!followsSystem) return fixedLight
			// AppCompat can override night mode for the activity independently of the device.
			val mode = Resources.getSystem().configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
			return mode == Configuration.UI_MODE_NIGHT_NO
		}
	private val saveFile by lazy { ViewModelProvider(this)[ConnectorSaveFileState::class.java] }
	private val saveLauncher =
		registerForActivityResult(StartActivityForResult(), ::onSaveDocumentResult)
	internal var saveResolver: ContentResolver? = null
	private val accessibility by lazy {
		getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
	}
	private val touchExplorationListener =
		AccessibilityManager.TouchExplorationStateChangeListener { showToolbar() }

	override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
		if (BuildConfig.MATRIX_CONNECTOR_ENABLED &&
			event.hasModifiers(KeyEvent.META_CTRL_ON) &&
			event.repeatCount == 0
		) {
			val state = viewer.image.value
			if (keyCode == KeyEvent.KEYCODE_C && state is ImageState.Loaded) {
				copyImage(state.mimeType)
				return true
			}
			if (keyCode == KeyEvent.KEYCODE_S && offersImageSave(state, stagedSource())) {
				saveCopy((state as? ImageState.Loaded)?.mimeType)
				return true
			}
		}
		if (BuildConfig.MATRIX_CONNECTOR_ENABLED &&
			loaded != null &&
			event.hasNoModifiers() &&
			event.repeatCount == 0
		) {
			val photo: PhotoView = findViewById(R.id.connectorImageView)
			when (keyCode) {
				KeyEvent.KEYCODE_R -> viewer.rotateQuarterTurn()
				KeyEvent.KEYCODE_0 -> photo.fitImage()
				KeyEvent.KEYCODE_PLUS,
				KeyEvent.KEYCODE_EQUALS,
				KeyEvent.KEYCODE_NUMPAD_ADD,
				-> photo.zoomStep(zoomIn = true)
				KeyEvent.KEYCODE_MINUS,
				KeyEvent.KEYCODE_NUMPAD_SUBTRACT,
				-> photo.zoomStep(zoomIn = false)
				else -> return super.onKeyDown(keyCode, event)
			}
			return true
		}
		return super.onKeyDown(keyCode, event)
	}

	/** Mirrors the conditions in [onKeyDown], so only keys that would act are listed. */
	@RequiresApi(Build.VERSION_CODES.N)
	override fun onProvideKeyboardShortcuts(
		data: MutableList<KeyboardShortcutGroup>,
		menu: Menu?,
		deviceId: Int,
	) {
		super.onProvideKeyboardShortcuts(data, menu, deviceId)
		if (!BuildConfig.MATRIX_CONNECTOR_ENABLED) return
		val state = viewer.image.value
		val items = mutableListOf<KeyboardShortcutInfo>()
		fun add(label: Int, key: Int, modifiers: Int = 0) =
			items.add(KeyboardShortcutInfo(getString(label), key, modifiers))
		if (loaded != null) {
			add(R.string.matrix_image_rotate, KeyEvent.KEYCODE_R)
			add(R.string.matrix_image_fit, KeyEvent.KEYCODE_0)
			add(R.string.matrix_image_zoom_in, KeyEvent.KEYCODE_PLUS)
			add(R.string.matrix_image_zoom_out, KeyEvent.KEYCODE_MINUS)
		}
		if (state is ImageState.Loaded) {
			add(R.string.matrix_image_copy, KeyEvent.KEYCODE_C, KeyEvent.META_CTRL_ON)
		}
		if (offersImageSave(state, stagedSource())) {
			add(R.string.connector_file_save_copy, KeyEvent.KEYCODE_S, KeyEvent.META_CTRL_ON)
		}
		if (items.isNotEmpty()) {
			data.add(KeyboardShortcutGroup(getString(R.string.matrix_image_shortcuts), items))
		}
	}

	override fun onCreateOptionsMenu(menu: Menu): Boolean {
		super.onCreateOptionsMenu(menu)
		if (BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			menu.addImageFit(loaded) { findViewById<PhotoView>(R.id.connectorImageView).fitImage() }
			if (loaded != null) {
				menu.addImageZoom(findViewById(R.id.connectorImageView))
			}
			menu.addImageRotate(loaded) { viewer.rotateQuarterTurn() }
			addBackdropOptions(menu, loaded)
			menu.addImageDetails(this, loaded)
			menu.addImagePrint(this) { loaded }
			menu.addImageShare(viewer.image.value as? ImageState.Loaded, ::shareImage)
			menu.addImageShareRotated(viewer.image.value as? ImageState.Loaded, ::shareRotatedCopy)
			menu.addImageOpenWith(viewer.image.value as? ImageState.Loaded, ::openImageWith)
			(viewer.image.value as? ImageState.Loaded)?.let { image ->
				val label = R.string.matrix_image_wallpaper
				menu.add(Menu.NONE, label, Menu.NONE, label).setOnMenuItemClickListener {
					withSharableImage(image.mimeType, action = ::cropWallpaper)
					true
				}
			}
			menu.addImageCopy(viewer.image.value as? ImageState.Loaded, ::copyImage)
			menu.addImageSave(viewer.image.value, stagedSource(), ::saveCopy)
		}
		return true
	}

	internal fun addBackdropOptions(menu: Menu, image: ImageState.Loaded?) {
		if (image == null) return
		menu.addImageBackdrop(image, fixedLight, enabled = !followsSystem, onToggle = ::toggleBackdrop)
		val label = R.string.matrix_image_follow_system
		menu.add(Menu.NONE, label, Menu.NONE, label).apply {
			isCheckable = true
			isChecked = followsSystem
			setOnMenuItemClickListener {
				preferences.edit().putBoolean(PREF_FOLLOW_SYSTEM, !followsSystem).apply()
				refreshBackdrop()
				true
			}
		}
	}

	internal fun toggleBackdrop() {
		preferences.edit().putBoolean(PREF_LIGHT_BACKDROP, !fixedLight).apply()
		refreshBackdrop()
	}

	private fun refreshBackdrop() {
		findViewById<View>(R.id.connectorImageRoot).showBackdrop(lightBackdrop)
		invalidateOptionsMenu()
	}

	override fun onCreate(state: Bundle?) {
		super.onCreate(state)
		showViewer(state)
	}

	/** Everything `onCreate()` does that doesn't need the application's Dagger graph. */
	internal fun showViewer(state: Bundle?) {
		setContentView(R.layout.activity_connector_image_viewer)
		// The overlay theme has no window action bar, so supply the toolbar for title and up.
		setUpCustomToolbar(false)
		title = ConnectorFileMetadataFormatter.sanitizeFileName(
			stagedSource()?.let(::attachmentName),
			getString(R.string.connector_message_photo),
		)
		findViewById<View>(R.id.connectorImageRoot).showBackdrop(lightBackdrop)
		val photoView: PhotoView = findViewById(R.id.connectorImageView)
		val progress: ProgressBar = findViewById(R.id.connectorImageProgress)
		val error: TextView = findViewById(R.id.connectorImageError)
		viewer.image.observe(this) { image ->
			progress.visibility = if (image is ImageState.Loading) View.VISIBLE else View.GONE
			error.visibility = if (image is ImageState.Failed) View.VISIBLE else View.GONE
			loaded = image as? ImageState.Loaded
			photoView.showImage(loaded?.bitmap)
			invalidateOptionsMenu()
			showToolbar()
		}
		photoView.setOnViewTapListener { _, _, _ -> toggleToolbar() }
		accessibility.addTouchExplorationStateChangeListener(touchExplorationListener)
		saveFile.result.observe(this, ::onSaveResult)
		val file = stagedSource()
		viewer.restoredQuarterTurns = state?.getInt(STATE_QUARTER_TURNS) ?: 0
		viewer.load(file, ioExecutor)
	}

	private fun toggleToolbar() {
		// A hidden toolbar would be out of reach of a screen reader.
		if (accessibility.isTouchExplorationEnabled) return
		viewer.toolbarHidden = !viewer.toolbarHidden
		showToolbar()
	}

	private fun showToolbar() {
		val hidden = viewer.toolbarHidden &&
			viewer.image.value !is ImageState.Failed &&
			!accessibility.isTouchExplorationEnabled
		findViewById<View>(R.id.toolbar).visibility = if (hidden) View.GONE else View.VISIBLE
	}

	override fun onDestroy() {
		accessibility.removeTouchExplorationStateChangeListener(touchExplorationListener)
		super.onDestroy()
	}

	private fun stagedSource() = stagedImageFile(cacheDir, intent.getStringExtra(EXTRA_IMAGE_PATH))

	private fun attachmentName(staged: File) = staged.name.replaceFirst(STAGING_PREFIX, "")

	/** Opens the staged file in another app for viewing, without the viewer's rotation. */
	internal fun openImageWith(mimeType: String?) = withSharableImage(mimeType, action = ::viewImage)

	/** Shares the staged file as downloaded, without the viewer's rotation. */
	internal fun shareImage(mimeType: String?) = withSharableImage(mimeType, action = ::sendImage)

	/** Shares a PNG of the rotated image on screen, leaving the staged file as downloaded. */
	private fun shareRotatedCopy(image: ImageState.Loaded) = withSharableImage(
		image.mimeType,
		prepare = { source, _ -> exportRotated(source, image.bitmap) },
	) { copy, _ -> sendImage(copy, "image/png") }

	/** The copy sits beside the staged file, so it is removed along with that download. */
	private fun exportRotated(source: File, bitmap: Bitmap): File? {
		var partial: File? = null
		return try {
			// Not mkdirs(): a download removed in the meantime must stay removed.
			val dir = File(source.parentFile, ROTATED_DIR_NAME).apply { mkdir() }
			val temp = File.createTempFile("export", null, dir).also { partial = it }
			val written = temp.outputStream().use {
				bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
			}
			val name = attachmentName(source).substringBeforeLast('.')
			val copy = File(dir, "$name-rotated.png")
			copy.takeIf { written && temp.renameTo(it) }
		} catch (e: IOException) {
			null
		} catch (e: RuntimeException) {
			null
		} finally {
			partial?.delete()
		}
	}

	/** Puts a copy of the staged file on the clipboard, without the viewer's rotation. */
	internal fun copyImage(mimeType: String?, sdkInt: Int = Build.VERSION.SDK_INT) =
		withSharableImage(mimeType, ::stageCopy) { copy, type -> clipImage(copy, type, sdkInt) }

	private fun withSharableImage(
		mimeType: String?,
		prepare: (File, String) -> File? = { source, _ -> source },
		action: (File, String) -> Unit,
	) {
		val source = stagedSource()?.takeIf { it.isFile }
			?: return showShareError(R.string.connector_downloaded_file_unavailable)
		val type = ConnectorCachedFileCopy.mimeType(mimeType, source.name)
		val extension = source.extension.lowercase(Locale.ROOT)
		runCatching {
			ioExecutor.execute {
				// Refuse what the timeline's Share refuses; this reads the file.
				val executable =
					ConnectorConversationActivity.isExecutable(source, type, extension)
				val file = if (executable) null else prepare(source, type)
				runOnUiThread {
					if (isFinishing || isDestroyed) return@runOnUiThread
					if (file == null) {
						showShareError(R.string.error_start_activity)
					} else {
						action(file, type)
					}
				}
			}
		}.onFailure { showShareError(R.string.error_start_activity) }
	}

	internal fun wallpaperUri(source: File, type: String): Uri {
		val uri = providerUri(source)
		val types = MimeTypeMap.getSingleton()
		if (types.getMimeTypeFromExtension(source.extension)?.startsWith("image/") == true) {
			return uri
		}
		val extension = types.getExtensionFromMimeType(type) ?: return uri
		return uri.buildUpon().appendQueryParameter(WALLPAPER_EXTENSION, extension).build()
	}

	private fun cropWallpaper(source: File, type: String) {
		try {
			val uri = wallpaperUri(source, type)
			val crop = WallpaperManager.getInstance(this).getCropAndSetWallpaperIntent(uri)
			crop.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
			crop.clipData = ClipData.newRawUri(null, uri)
			startActivity(crop)
		} catch (e: ActivityNotFoundException) {
			showShareError(R.string.matrix_wallpaper_unavailable)
		} catch (e: IllegalArgumentException) {
			showShareError(R.string.matrix_wallpaper_unavailable)
		} catch (e: SecurityException) {
			showShareError(R.string.matrix_wallpaper_unavailable)
		}
	}

	private fun viewImage(source: File, type: String) =
		launchChooser(source, getString(R.string.matrix_image_open_with)) { uri ->
			val viewType = if (type.startsWith("image/")) type else "image/*"
			val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, viewType)
			val handled = view.resolveActivity(packageManager) != null ||
				packageManager.queryIntentActivities(view, 0).isNotEmpty()
			if (handled) view else null
		}

	private fun sendImage(source: File, type: String) = launchChooser(source, null) { uri ->
		Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
	}

	private fun launchChooser(source: File, title: CharSequence?, build: (Uri) -> Intent?) {
		if (!source.isFile) return showShareError(R.string.connector_downloaded_file_unavailable)
		try {
			val uri = providerUri(source)
			val target = build(uri) ?: return showShareError(R.string.error_start_activity)
			target.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
			target.clipData = ClipData.newRawUri(null, uri)
			val chooser = Intent.createChooser(target, title)
				.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
			startActivity(chooser)
		} catch (e: ActivityNotFoundException) {
			showShareError(R.string.error_start_activity)
		} catch (e: IllegalArgumentException) {
			showShareError(R.string.error_start_activity)
		} catch (e: SecurityException) {
			showShareError(R.string.error_start_activity)
		}
	}

	private fun providerUri(source: File) = FileProvider.getUriForFile(
		this,
		"${applicationContext.packageName}.connector.fileprovider",
		source,
	)

	/** The staged file goes with its conversation, so the clipboard gets its own copy. */
	private fun stageCopy(source: File, type: String): File? {
		var name = ConnectorCachedFileCopy.suggestedName(attachmentName(source), type)
		// The provider types a file by its extension, and the composer only pastes images.
		if (!ConnectorCachedFileCopy.mimeType(null, name).startsWith("image/")) {
			MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.let { name += ".$it" }
		}
		val root = ConnectorConversationActivity.clipboardDir(cacheDir)
		return runCatching { source.copyTo(File(root, "${UUID.randomUUID()}/$name")) }.getOrNull()
	}

	/** The system grants the pasting app read access to the clip's content URI. */
	private fun clipImage(source: File, type: String, sdkInt: Int) {
		if (!source.isFile) return showShareError(R.string.connector_downloaded_file_unavailable)
		val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
		try {
			val item = ClipData.Item(providerUri(source))
			clipboard.setPrimaryClip(ClipData(null, arrayOf(type), item))
		} catch (e: IllegalArgumentException) {
			return showShareError(R.string.error_start_activity)
		} catch (e: SecurityException) {
			return showShareError(R.string.error_start_activity)
		}
		// Only one image is on the clipboard, so earlier copies can go.
		source.parentFile?.parentFile?.listFiles()
			?.filter { it != source.parentFile }
			?.forEach { it.deleteRecursively() }
		// Android 13 and later confirm clipboard writes themselves.
		if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
			Toast.makeText(this, R.string.matrix_image_copied, Toast.LENGTH_SHORT).show()
		}
	}

	private fun showShareError(message: Int) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

	internal fun saveCopy(mimeType: String?) {
		val source = stagedSource()?.takeIf { it.isFile }
			?: return onSaveResult(ConnectorCachedFileCopy.Result.MISSING_SOURCE)
		if (!saveFile.beginPick("", source, null)) return
		val mime = ConnectorCachedFileCopy.mimeType(mimeType, source.name)
		val name = ConnectorCachedFileCopy.suggestedName(attachmentName(source), mime)
		val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
			.setType(mime).putExtra(Intent.EXTRA_TITLE, name)
		runCatching { saveLauncher.launch(intent) }.onFailure {
			saveFile.finish(ConnectorCachedFileCopy.Result.FAILED, ConnectorSaveFileState.Phase.PICKING)
		}
	}

	internal fun onSaveDocumentResult(result: ActivityResult) {
		val uri = result.data?.data?.takeIf { result.resultCode == RESULT_OK }
		// A recreated process has lost the pending pick, but the intent still names the source.
		if (!saveFile.isBusy) stagedSource()?.let { saveFile.beginPick("", it, null) }
		val request = saveFile.beginCopy(uri != null) ?: return
		val resolver = saveResolver ?: contentResolver
		runCatching {
			ConnectorCachedFileCopy.copy(request.source, uri!!, resolver, ioExecutor, saveFile::deliver)
		}.onFailure { saveFile.deliver(ConnectorCachedFileCopy.Result.FAILED) }
	}

	internal fun onSaveResult(result: ConnectorCachedFileCopy.Result?) {
		val message = when (result) {
			ConnectorCachedFileCopy.Result.SAVED -> R.string.connector_file_saved
			ConnectorCachedFileCopy.Result.MISSING_SOURCE -> R.string.connector_file_save_missing
			ConnectorCachedFileCopy.Result.FAILED -> R.string.connector_file_save_failed
			null -> return
		}
		Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
		saveFile.acknowledge()
	}

	override fun onSaveInstanceState(outState: Bundle) {
		super.onSaveInstanceState(outState)
		saveViewer(outState)
	}

	internal fun saveViewer(outState: Bundle) =
		outState.putInt(STATE_QUARTER_TURNS, viewer.quarterTurns)

	override fun onOptionsItemSelected(item: MenuItem): Boolean {
		if (item.itemId == android.R.id.home) {
			onBackPressed()
			return true
		}
		return super.onOptionsItemSelected(item)
	}
}

/** Match the conversation viewer's zoom levels, relative to the upright image at fit. */
internal fun PhotoView.showImage(bitmap: Bitmap?) {
	setScaleLevels(1f, 2f, 4f)
	// PhotoView resets its pan and zoom matrix when the drawable changes.
	setImageBitmap(bitmap)
}

/** Undoes pinch zoom and pan so every edge of the image is on screen again. */
internal fun PhotoView.fitImage() = setScale(minimumScale, false)

/** Moves one configured zoom level in or out, stopping at either end. */
internal fun PhotoView.zoomStep(zoomIn: Boolean) {
	// A pinch can leave the scale anywhere between the configured levels.
	val current = scale
	// Animated zoom can finish slightly above or below the requested level.
	val tolerance = 0.001f
	val target = when {
		zoomIn && current < mediumScale - tolerance -> mediumScale
		zoomIn -> maximumScale
		current > mediumScale + tolerance -> mediumScale
		else -> minimumScale
	}
	if (target != current) setScale(target, false)
}

internal fun Menu.addImageFit(image: ImageState.Loaded?, onFit: () -> Unit) {
	if (image == null) return
	add(R.string.matrix_image_fit).apply {
		setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
		setOnMenuItemClickListener {
			onFit()
			true
		}
	}
}

internal fun Menu.addImageZoom(photo: PhotoView) {
	if (photo.drawable == null) return

	fun addStep(label: Int, zoomIn: Boolean) {
		add(Menu.NONE, label, Menu.NONE, label).setOnMenuItemClickListener {
			if (photo.drawable == null) return@setOnMenuItemClickListener false
			photo.zoomStep(zoomIn)
			true
		}
	}

	addStep(R.string.matrix_image_zoom_in, true)
	addStep(R.string.matrix_image_zoom_out, false)
}

internal fun Menu.addImageRotate(image: ImageState.Loaded?, onRotate: () -> Unit) {
	if (image == null) return
	add(R.string.matrix_image_rotate).setOnMenuItemClickListener {
		onRotate()
		true
	}
}

/** Colours only the view behind the image, so transparent artwork stays visible. */
internal fun View.showBackdrop(light: Boolean) =
	setBackgroundColor(if (light) Color.WHITE else Color.BLACK)

internal fun Menu.addImageBackdrop(
	image: ImageState.Loaded?,
	light: Boolean,
	enabled: Boolean = true,
	onToggle: () -> Unit,
) {
	if (image == null) return
	add(R.string.matrix_image_light_background).apply {
		isCheckable = true
		isEnabled = enabled
		isChecked = light
		setOnMenuItemClickListener {
			onToggle()
			true
		}
	}
}

internal fun Menu.addImageOpenWith(image: ImageState.Loaded?, onOpenWith: (String?) -> Unit) {
	if (image == null) return
	val label = R.string.matrix_image_open_with
	add(Menu.NONE, label, Menu.NONE, label).setOnMenuItemClickListener {
		onOpenWith(image.mimeType)
		true
	}
}

internal fun Menu.addImagePrint(context: Context, current: () -> ImageState.Loaded?) {
	if (current() == null ||
		!context.packageManager.hasSystemFeature(PackageManager.FEATURE_PRINTING)
	) {
		return
	}
	add(R.string.matrix_image_print).setOnMenuItemClickListener {
		val bitmap = current()?.bitmap ?: return@setOnMenuItemClickListener false
		try {
			PrintHelper(context).apply {
				scaleMode = PrintHelper.SCALE_MODE_FIT
			}.printBitmap(context.getString(R.string.connector_message_photo), bitmap)
		} catch (e: RuntimeException) {
			Toast.makeText(context, R.string.matrix_image_print_failed, Toast.LENGTH_SHORT).show()
		}
		true
	}
}

internal fun Menu.addImageShare(image: ImageState.Loaded?, onShare: (String?) -> Unit) {
	if (image == null) return
	add(R.string.share_button).setOnMenuItemClickListener {
		onShare(image.mimeType)
		true
	}
}

private fun Menu.addImageShareRotated(
	image: ImageState.Loaded?,
	onShare: (ImageState.Loaded) -> Unit,
) {
	if (image == null || image.quarterTurns == 0) return
	val label = R.string.matrix_image_share_rotated
	add(Menu.NONE, label, Menu.NONE, label).setOnMenuItemClickListener {
		onShare(image)
		true
	}
}

internal fun Menu.addImageCopy(image: ImageState.Loaded?, onCopy: (String?) -> Unit) {
	if (image == null) return
	add(R.string.matrix_image_copy).setOnMenuItemClickListener {
		onCopy(image.mimeType)
		true
	}
}

/** An image that failed to decode can still be saved, as long as its staged file exists. */
private fun offersImageSave(state: ImageState?, source: File?) =
	state is ImageState.Loaded || (state is ImageState.Failed && source?.isFile == true)

internal fun Menu.addImageSave(state: ImageState?, source: File?, onSave: (String?) -> Unit) {
	if (!offersImageSave(state, source)) return
	val image = state as? ImageState.Loaded
	add(R.string.connector_file_save_copy).setOnMenuItemClickListener {
		onSave(image?.mimeType)
		true
	}
}

internal fun Menu.addImageDetails(
	context: Context,
	image: ImageState.Loaded?,
	sdkInt: Int = Build.VERSION.SDK_INT,
) {
	if (image == null) return
	add(R.string.matrix_image_details).setOnMenuItemClickListener {
		val format = image.mimeType?.substringAfter('/', "")
			?.takeIf { it.isNotBlank() }
			?.uppercase(Locale.ROOT)
			?: context.getString(R.string.matrix_image_unknown_format)
		var info = context.getString(R.string.matrix_image_info, image.width, image.height, format)
		if (image.quarterTurns != 0) {
			val degrees = image.quarterTurns * 90
			info += "\n" + context.getString(R.string.matrix_image_info_rotation, degrees)
		}
		ConnectorFileMetadataFormatter.formatFileSize(context, image.fileSize)?.let {
			info += "\n" + context.getString(R.string.matrix_image_info_size, it)
		}
		AlertDialog.Builder(context)
			.setTitle(R.string.matrix_image_details)
			.setMessage(info)
			.setView(
				TextView(context).apply {
					setText(image.gpsStatus)
					val inset = (24 * resources.displayMetrics.density).toInt()
					setPadding(inset, 0, inset, inset)
				},
			)
			.setNeutralButton(android.R.string.copy) { _, _ -> copyImageInfo(context, info, sdkInt) }
			.setPositiveButton(android.R.string.ok, null)
			.show()
		true
	}
}

private fun copyImageInfo(context: Context, info: String, sdkInt: Int) {
	val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
	clipboard.setPrimaryClip(ClipData.newPlainText(null, info))
	// Android 13 and later confirm clipboard writes themselves.
	if (sdkInt < Build.VERSION_CODES.TIRAMISU) {
		Toast.makeText(context, R.string.matrix_image_details_copied, Toast.LENGTH_SHORT).show()
	}
}

internal sealed class ImageState {
	object Loading : ImageState()
	object Failed : ImageState()
	data class Loaded(
		val bitmap: Bitmap,
		val width: Int,
		val height: Int,
		val mimeType: String?,
		val quarterTurns: Int = 0,
		val fileSize: Long? = null,
		val gpsStatus: Int = R.string.matrix_gps_unreadable,
	) : ImageState()
}

/** Retains the decoded image across rotation so it is decoded at most once per viewer. */
internal class ConnectorImageViewerState(
	private val decode: (
		File,
	) -> ImageState.Loaded? = { ConnectorImageViewerActivity.decodeImage(it) },
) : ViewModel() {
	val image = MutableLiveData<ImageState>()

	/** Kept across rotation; the error state and touch exploration override it. */
	var toolbarHidden = false

	/** Session rotation from saved state, applied when a new viewer decodes the image. */
	var restoredQuarterTurns = 0

	/** The rotation to save; falls back to the restored one until the image is decoded. */
	val quarterTurns: Int
		get() = (image.value as? ImageState.Loaded)?.quarterTurns ?: restoredQuarterTurns

	@Volatile private var cleared = false

	fun load(file: File?, executor: Executor) {
		if (image.value != null) return
		if (file == null) {
			image.value = ImageState.Failed
			return
		}
		image.value = ImageState.Loading
		val turns = restoredQuarterTurns
		try {
			executor.execute {
				val loaded = decode(file)?.let { rotate(it, turns) }
				if (cleared) {
					loaded?.bitmap?.recycle()
					return@execute
				}
				image.postValue(loaded ?: ImageState.Failed)
			}
		} catch (e: RuntimeException) {
			image.value = ImageState.Failed
		}
	}

	fun rotateQuarterTurn() {
		val current = image.value as? ImageState.Loaded ?: return
		val rotated = rotate(current, 1, recycle = false)
		if (rotated !== current) image.value = rotated
	}

	/** Returns [image] unchanged if there is nothing to turn or the bitmap can't be rotated. */
	private fun rotate(
		image: ImageState.Loaded,
		turns: Int,
		recycle: Boolean = true,
	): ImageState.Loaded {
		val orientation = when (turns) {
			1 -> ExifInterface.ORIENTATION_ROTATE_90
			2 -> ExifInterface.ORIENTATION_ROTATE_180
			3 -> ExifInterface.ORIENTATION_ROTATE_270
			else -> return image
		}
		val bitmap = runCatching {
			ConnectorImageViewerActivity.orient(image.bitmap, orientation, recycle)
		}.getOrNull() ?: return image
		return image.copy(bitmap = bitmap, quarterTurns = (image.quarterTurns + turns) % 4)
	}

	override fun onCleared() {
		cleared = true
	}
}
