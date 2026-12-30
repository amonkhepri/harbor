package org.briarproject.briar.android.connector

import android.app.Application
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixViewerOpenWithTest {
	@get:Rule
	val instantTaskExecutorRule = InstantTaskExecutorRule()
	private val app get() = RuntimeEnvironment.getApplication()

	@Before
	fun setUp() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		Localizer.initialize(app.getSharedPreferences("test", 0))
		resetFileProviderCache()
	}

	@After
	fun resetFileProviderCache() = FileProvider::class.java.getDeclaredField("sCache")
		.apply { isAccessible = true }
		.let { (it.get(null) as MutableMap<*, *>).clear() }

	@Test
	fun openWithLaunchesReadOnlyActionViewForKnownAndUnknownMimes() {
		val mimes = shadowOf(MimeTypeMap.getSingleton())
		mimes.addExtensionMimeTypMapping("jpg", "image/jpeg")
		mimes.addExtensionMimeTypMapping("txt", "text/plain")
		val png = stagedPng("known.png")
		val activity = openViewer(png)
		val pngUri = registerViewer(png, "image/png")
		assertTrue(menu(activity).performIdentifierAction(R.string.matrix_image_open_with, 0))
		assertViewChooser(activity, pngUri, "image/png")

		assertUnknownMime("noext", "image/*")
		assertUnknownMime("note.txt", "image/*")
		assertUnknownMime("photo.jpg", "image/jpeg")
	}

	@Test
	fun missingNoHandlerUnstagedOrExecutableFileIsNotOpened() {
		val noHandler = openViewer(stagedPng("nohandler.png"))
		assertTrue(menu(noHandler).performIdentifierAction(R.string.matrix_image_open_with, 0))
		assertRefused(noHandler, R.string.error_start_activity)

		val gone = stagedPng("gone.png").also { registerViewer(it, "image/png") }
		val missing = openViewer(gone)
		val missingMenu = menu(missing)
		assertTrue(gone.delete())
		assertTrue(missingMenu.performIdentifierAction(R.string.matrix_image_open_with, 0))
		assertRefused(missing, R.string.connector_downloaded_file_unavailable)

		val outside = File(app.cacheDir, "outside.png").apply { writeText("x") }
		val unstaged = openViewer(outside).apply { openImageWith("image/png") }
		assertRefused(unstaged, R.string.connector_downloaded_file_unavailable)
		val script = stagedPng("script.png").apply { writeText("#!/bin/sh\n") }
		registerViewer(script, "image/png")
		val executable = openViewer(script).apply { openImageWith("image/png") }
		assertRefused(executable, R.string.error_start_activity)
	}

	@Test
	fun menuOmitsOpenWithWhileLoadingOrFailed() {
		val id = R.string.matrix_image_open_with
		assertNull(menu(openViewer(stagedPng("loading.png")) { }).findItem(id))
		val absent = File(app.cacheDir, "matrix_attachments/open/missing.png")
		assertNull(menu(openViewer(absent)).findItem(id))
	}

	private fun assertUnknownMime(name: String, expectedMime: String) {
		val file = stagedPng(name)
		val viewer = openViewer(file)
		val uri = registerViewer(file, expectedMime)
		viewer.openImageWith(null)
		assertViewChooser(viewer, uri, expectedMime)
	}

	private fun assertViewChooser(activity: ConnectorImageViewerActivity, uri: Uri, mime: String) {
		shadowOf(Looper.getMainLooper()).idle()
		val chooser = shadowOf(activity).nextStartedActivity
		assertEquals(Intent.ACTION_CHOOSER, chooser.action)
		val title = app.getString(R.string.matrix_image_open_with)
		assertEquals(title, chooser.getStringExtra(Intent.EXTRA_TITLE))
		@Suppress("DEPRECATION")
		val view = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(Intent.ACTION_VIEW, view.action)
		assertEquals(uri, view.data)
		assertEquals("content", view.data?.scheme)
		assertEquals(mime, view.type)
		assertEquals(uri, view.clipData!!.getItemAt(0).uri)
		for (intent in listOf(view, chooser)) {
			assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
			assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
		}
	}

	private fun registerViewer(file: File, mimeType: String): Uri {
		val uri = FileProvider.getUriForFile(app, "${app.packageName}.connector.fileprovider", file)
		val info = ResolveInfo().apply { activityInfo = ActivityInfo() }
		info.activityInfo.packageName = "org.example.gallery"
		info.activityInfo.name = "org.example.gallery.ViewActivity"
		shadowOf(app.packageManager)
			.addResolveInfoForIntent(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mimeType), info)
		return uri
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
