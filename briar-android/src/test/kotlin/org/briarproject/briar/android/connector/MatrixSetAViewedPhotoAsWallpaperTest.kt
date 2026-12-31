package org.briarproject.briar.android.connector

import android.app.Application
import android.app.WallpaperManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.webkit.MimeTypeMap
import androidx.appcompat.view.menu.MenuBuilder
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.content.FileProvider
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.util.concurrent.Executor
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.xpath.XPathFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixSetAViewedPhotoAsWallpaperTest {
	@get:Rule
	val instantTaskExecutorRule = InstantTaskExecutorRule()
	private val app get() = RuntimeEnvironment.getApplication()

	@Before
	fun setUp() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		Localizer.initialize(app.getSharedPreferences("test", 0))
		shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypMapping("png", "image/png")
		resetFileProviderCache()
	}

	@After
	fun resetFileProviderCache() = FileProvider::class.java.getDeclaredField("sCache")
		.apply { isAccessible = true }
		.let { (it.get(null) as MutableMap<*, *>).clear() }

	@Test
	fun wallpaperGrantsTemporaryReadAccessToStagedPhoto() {
		val file = stagedPng("photo.png")
		val activity = openViewer(file)
		val uri = FileProvider.getUriForFile(app, "${app.packageName}.connector.fileprovider", file)
		assertHandoff(activity, uri)
	}

	private fun assertHandoff(activity: ConnectorImageViewerActivity, uri: Uri) {
		val crop = Intent(WallpaperManager.ACTION_CROP_AND_SET_WALLPAPER, uri)
			.setPackage("com.android.wallpapercropper")
		val info = ResolveInfo().apply {
			activityInfo = ActivityInfo().apply {
				packageName = crop.`package`
				name = "CropActivity"
			}
		}
		shadowOf(app.packageManager).addResolveInfoForIntent(crop, info)
		assertTrue(menu(activity).performIdentifierAction(R.string.matrix_image_wallpaper, 0))
		shadowOf(Looper.getMainLooper()).idle()
		val launched = shadowOf(activity).nextStartedActivity
		assertEquals(crop.action, launched.action)
		assertEquals(uri, launched.data)
		assertEquals(uri, launched.clipData!!.getItemAt(0).uri)
		assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, launched.flags)
	}

	@Test
	fun manifestAllowsWallpaperManagerToFindHomeAndCropper() {
		val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder()
			.parse(File("src/main/AndroidManifest.xml"))
		val xpath = XPathFactory.newInstance().newXPath()
		fun hasQuery(action: String, data: String): Boolean {
			val query = "/manifest/queries/intent[action/@*[.='$action'] and $data]"
			return xpath.evaluate("boolean($query)", manifest).toBoolean()
		}
		assertTrue(hasQuery(Intent.ACTION_MAIN, "category/@*[.='${Intent.CATEGORY_HOME}']"))
		assertTrue(
			hasQuery(WallpaperManager.ACTION_CROP_AND_SET_WALLPAPER, "data/@*[.='image/*']"),
		)
	}

	@Test
	fun extensionlessPhotoGetsAnImageProviderType() {
		assertProviderImage(stagedPng("photo"))
	}

	@Test
	fun uppercaseExtensionGetsAnImageProviderType() {
		assertProviderImage(stagedPng("photo.PNG"))
	}

	private fun assertProviderImage(source: File) {
		val activity = openViewer(source)
		val uri = activity.wallpaperUri(source, "image/png")
		assertEquals("image/png", app.contentResolver.getType(uri))
		repeat(2) { assertHandoff(activity, uri) }
		val bytes = app.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
		assertTrue(source.readBytes().contentEquals(bytes))
		val conversation = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		assertTrue(conversation.deleteDownloadedFile(source))
		assertTrue(source.parentFile!!.delete())
		assertTrue(
			runCatching { app.contentResolver.openInputStream(uri)?.close() }
				.exceptionOrNull() is java.io.FileNotFoundException,
		)
	}

	@Test
	fun unavailableCropperShowsFeedback() {
		val activity = openViewer(stagedPng("photo.png"))
		assertTrue(menu(activity).performIdentifierAction(R.string.matrix_image_wallpaper, 0))
		assertRefused(activity, R.string.matrix_wallpaper_unavailable)
	}

	@Test
	fun wallpaperRequiresLoadedImageAndExistingSource() {
		val file = stagedPng("photo.png")
		val id = R.string.matrix_image_wallpaper
		assertNull(menu(openViewer(file) { }).findItem(id))
		val activity = openViewer(file)
		val menu = menu(activity)
		assertTrue(file.delete())
		assertTrue(menu.performIdentifierAction(id, 0))
		assertRefused(activity, R.string.connector_downloaded_file_unavailable)
	}

	private fun assertRefused(activity: ConnectorImageViewerActivity, message: Int) {
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals(activity.getString(message), ShadowToast.getTextOfLatestToast())
	}

	private fun menu(activity: ConnectorImageViewerActivity) =
		MenuBuilder(app).also { activity.onCreateOptionsMenu(it) }

	private fun stagedPng(name: String) = File(app.cacheDir, "matrix_attachments/open/$name").apply {
		parentFile!!.mkdirs()
		val bitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888)
		outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
	}

	private fun openViewer(file: File, executor: (Runnable) -> Unit = { it.run() }) =
		Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(app, file),
		).get().apply {
			setTheme(R.style.BriarTheme_ActionBarOverlay)
			ioExecutor = Executor(executor)
			showViewer(null)
		}
}
