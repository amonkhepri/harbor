package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Menu
import android.view.View
import android.widget.PopupMenu
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
import java.util.UUID
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorImageViewerShareTest {

	@get:Rule
	val instantTaskExecutorRule = InstantTaskExecutorRule()

	private val application get() = RuntimeEnvironment.getApplication()

	@Test
	fun shareSendsTheStagedFileWithAReadOnlyGrant() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val file = stagedPng()
		val activity = openViewer(file)

		click(menu(activity))

		val chooser = shadowOf(activity).nextStartedActivity
		assertEquals(Intent.ACTION_CHOOSER, chooser.action)
		@Suppress("DEPRECATION")
		val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(Intent.ACTION_SEND, send.action)
		assertEquals("image/png", send.type)
		@Suppress("DEPRECATION")
		val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
		assertEquals("${application.packageName}.connector.fileprovider", uri.authority)
		assertEquals(listOf("matrix_attachments", "share", file.name), uri.pathSegments)
		assertEquals(uri, send.clipData!!.getItemAt(0).uri)
		for (intent in listOf(send, chooser)) {
			assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
			assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
		}
	}

	@Test
	fun missingOrUnstagedOrExecutableFileIsNotShared() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val gone = stagedPng()
		val missing = openViewer(gone)
		val menu = menu(missing)
		assertTrue(gone.delete())
		click(menu)
		assertRefused(missing, R.string.connector_downloaded_file_unavailable)

		val outside = File(application.cacheDir, "outside.png").apply { writeText("x") }
		val unstaged = openViewer(outside)
		unstaged.shareImage("image/png")
		assertRefused(unstaged, R.string.connector_downloaded_file_unavailable)

		val script = stagedPng().apply { writeText("#!/bin/sh\n") }
		val executable = openViewer(script)
		executable.shareImage("image/png")
		assertRefused(executable, R.string.error_start_activity)
	}

	@Test
	fun thereIsNoShareEntryWhileLoading() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val activity = openViewer(stagedPng()) { }

		assertNull(shareItem(menu(activity)))
	}

	private fun assertRefused(activity: ConnectorImageViewerActivity, message: Int) {
		shadowOf(Looper.getMainLooper()).idle()
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals(activity.getString(message), ShadowToast.getTextOfLatestToast())
	}

	private fun menu(activity: ConnectorImageViewerActivity): Menu {
		val context = ContextThemeWrapper(application, R.style.BriarTheme)
		val menu = PopupMenu(context, View(context)).menu
		activity.onCreateOptionsMenu(menu)
		return menu
	}

	private fun shareItem(menu: Menu) = (0 until menu.size()).map { menu.getItem(it) }
		.singleOrNull { it.title == application.getString(R.string.share_button) }

	private fun click(menu: Menu) {
		val item = shareItem(menu)
		assertNotNull(item)
		assertTrue(menu.performIdentifierAction(item!!.itemId, 0))
		shadowOf(Looper.getMainLooper()).idle()
	}

	private fun stagedPng() =
		File(application.cacheDir, "matrix_attachments/share/${UUID.randomUUID()}_photo.png")
			.apply {
				parentFile!!.mkdirs()
				val bitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888)
				outputStream().use {
					assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
				}
			}

	/** Shows the viewer without `onCreate()`, which needs the application's Dagger graph. */
	private fun openViewer(
		file: File,
		executor: (Runnable) -> Unit = { it.run() },
	): ConnectorImageViewerActivity {
		Localizer.initialize(application.getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(application, file),
		).get()
		activity.setTheme(R.style.BriarTheme_ActionBarOverlay)
		activity.ioExecutor = Executor(executor)
		activity.showViewer(null)
		return activity
	}
}
