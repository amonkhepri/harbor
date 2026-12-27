package org.briarproject.briar.android.connector

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Menu
import android.view.View
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.view.menu.MenuBuilder
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import java.util.UUID
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorImageCopyTest {

	@get:Rule
	val instantTaskExecutorRule = InstantTaskExecutorRule()

	private val application get() = RuntimeEnvironment.getApplication()
	private val clipboard
		get() = application.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

	@Before
	fun setUp() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		resetFileProviderCache()
	}

	@After
	fun resetFileProviderCache() = FileProvider::class.java.getDeclaredField("sCache")
		.apply { isAccessible = true }
		.let { (it.get(null) as MutableMap<*, *>).clear() }

	@Test
	fun copiesTheStagedFileUnrotatedWithItsMimeType() {
		val file = stagedPng()
		val bytes = file.readBytes()
		val activity = openViewer(file)
		val state = ViewModelProvider(activity)[ConnectorImageViewerState::class.java]
		state.rotateQuarterTurn()

		click(menu(activity), R.string.matrix_image_copy)

		val clip = clipboard.primaryClip!!
		assertEquals("image/png", clip.description.getMimeType(0))
		val uri = clip.getItemAt(0).uri
		assertEquals("${application.packageName}.connector.fileprovider", uri.authority)
		assertEquals(listOf("matrix_attachments", "clipboard"), uri.pathSegments.take(2))
		assertEquals("photo.png", uri.lastPathSegment)
		assertArrayEquals(bytes, copiedFile(uri).readBytes())
		assertArrayEquals(bytes, file.readBytes())
		assertToast(activity, R.string.matrix_image_copied)
	}

	@Test
	fun copyOutlivesTheConversationSweepUntilTheNextCopy() {
		val file = stagedPng()
		val first = copiedUri(file)

		ConnectorConversationActivity.sweepOrphanedDownloads(application.cacheDir)

		assertTrue(!file.exists())
		assertTrue(copiedFile(first).isFile)
		val second = copiedUri(stagedPng())
		assertTrue(!copiedFile(first).exists())
		assertTrue(copiedFile(second).isFile)
	}

	@Test
	fun leavesConfirmationToTheSystemFromAndroid13() {
		val activity = openViewer(stagedPng())

		activity.copyImage("image/png", sdkInt = 33)
		shadowOf(Looper.getMainLooper()).idle()

		assertEquals("image/png", clipboard.primaryClip!!.description.getMimeType(0))
		assertNull(ShadowToast.getLatestToast())
	}

	@Test
	fun missingUnstagedOrExecutableFileLeavesTheClipboardAlone() {
		clipboard.setPrimaryClip(ClipData.newPlainText(null, "kept"))
		val gone = stagedPng()
		val missing = openViewer(gone)
		val menu = menu(missing)
		assertTrue(gone.delete())
		click(menu, R.string.matrix_image_copy)
		assertRefused(missing, R.string.connector_downloaded_file_unavailable)

		val script = stagedPng().apply { writeText("#!/bin/sh\n") }
		val executable = openViewer(script)
		executable.copyImage("image/png")
		assertRefused(executable, R.string.error_start_activity)
	}

	private fun copiedUri(file: File): Uri {
		openViewer(file).copyImage("image/png")
		shadowOf(Looper.getMainLooper()).idle()
		return clipboard.primaryClip!!.getItemAt(0).uri
	}

	private fun copiedFile(uri: Uri) = File(application.cacheDir, uri.pathSegments.joinToString("/"))

	private fun assertRefused(activity: ConnectorImageViewerActivity, message: Int) {
		shadowOf(Looper.getMainLooper()).idle()
		assertEquals("kept", clipboard.primaryClip!!.getItemAt(0).text)
		assertToast(activity, message)
	}

	private fun assertToast(activity: ConnectorImageViewerActivity, message: Int) =
		assertEquals(activity.getString(message), ShadowToast.getTextOfLatestToast())

	private fun menu(activity: ConnectorImageViewerActivity): Menu {
		val context = ContextThemeWrapper(application, R.style.BriarTheme)
		val menu = PopupMenu(context, View(context)).menu
		activity.onCreateOptionsMenu(menu)
		return menu
	}

	private fun item(menu: Menu, title: Int) = (0 until menu.size()).map { menu.getItem(it) }
		.singleOrNull { it.title == application.getString(title) }

	private fun click(menu: Menu, title: Int) {
		assertTrue((menu as MenuBuilder).performItemAction(item(menu, title), 0))
		shadowOf(Looper.getMainLooper()).idle()
	}

	private fun stagedPng() =
		File(application.cacheDir, "matrix_attachments/copy/${UUID.randomUUID()}_photo.png")
			.apply {
				parentFile!!.mkdirs()
				val bitmap = Bitmap.createBitmap(4, 2, Bitmap.Config.ARGB_8888)
				outputStream().use {
					assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
				}
			}

	private fun openViewer(file: File): ConnectorImageViewerActivity {
		Localizer.initialize(application.getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(
			ConnectorImageViewerActivity::class.java,
			ConnectorImageViewerActivity.intent(application, file),
		).get()
		activity.setTheme(R.style.BriarTheme_ActionBarOverlay)
		activity.ioExecutor = Executor { it.run() }
		activity.showViewer(null)
		return activity
	}
}
