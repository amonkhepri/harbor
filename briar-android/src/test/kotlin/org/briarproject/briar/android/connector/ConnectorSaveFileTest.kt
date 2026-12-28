package org.briarproject.briar.android.connector

import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.view.KeyEvent
import android.widget.TextView
import androidx.activity.result.ActivityResult
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.content.FileProvider
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationAdapter.MessageViewHolder.Companion.ACTION_SHARE_FILE
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorSaveFileTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val uri = Uri.parse("content://example.provider/doc/1")
	private val ok = ActivityResult(android.app.Activity.RESULT_OK, Intent().setData(uri))
	private val cancel = ActivityResult(android.app.Activity.RESULT_CANCELED, null)
	private val work = mutableListOf<Runnable>()
	private val out = ByteArrayOutputStream()
	private val resolver = Mockito.mock(ContentResolver::class.java)
	private var observer: androidx.lifecycle.Observer<ConnectorCachedFileCopy.Result?>? = null

	// Robolectric changes cache directories between tests, but FileProvider retains its roots.
	@Before
	@After
	fun resetFileProviderCache() = FileProvider::class.java.getDeclaredField("sCache")
		.apply { isAccessible = true }
		.let { (it.get(null) as MutableMap<*, *>).clear() }

	@Before fun setUp() {
		val app = org.robolectric.RuntimeEnvironment.getApplication()
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		Mockito.`when`(resolver.openOutputStream(uri, "wt")).thenReturn(out)
	}

	@Test fun saveCopyHandlesSuccessCancelFailureAndMissingCache() {
		val a = buildActivity(ConnectorSaveFileState())
		val (file, item) = seed(a, "../report?.pdf")
		fun runSave(res: ActivityResult = ok, beforeResult: () -> Unit = {}) {
			a.onSaveCopyClicked(item)
			beforeResult()
			a.onSaveDocumentResult(res)
			while (work.isNotEmpty()) work.removeAt(0).run()
		}

		a.onSaveCopyClicked(item)
		val intent = shadowOf(a).nextStartedActivityForResult?.intent!!
		Assert.assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.action)
		Assert.assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE))
		Assert.assertEquals("application/pdf", intent.type)
		Assert.assertEquals("report_.pdf", intent.getStringExtra(Intent.EXTRA_TITLE))
		a.onSaveDocumentResult(ok)
		Assert.assertEquals(0, out.size())
		work.removeAt(0).run()
		Assert.assertArrayEquals("hello".toByteArray(), out.toByteArray())
		assertSnackbar(a, R.string.connector_file_saved)

		a.saveFileSnackbar = null
		runSave(cancel)
		Assert.assertNull(a.saveFileSnackbar)

		Mockito.`when`(resolver.openOutputStream(uri, "wt"))
			.thenThrow(java.io.FileNotFoundException("denied"))
		runSave()
		assertSnackbar(a, R.string.connector_file_save_failed)

		runSave { Assert.assertTrue(file.delete()) }
		Mockito.verify(resolver, Mockito.times(2)).openOutputStream(uri, "wt")
		assertSnackbar(a, R.string.connector_file_save_missing)
		val stateAfter = field("messageState").get(a) as ConnectorConversationMessageListState
		Assert.assertEquals(ConnectorDownloadState.IDLE, stateAfter.messages.single().downloadState)

		field("messageState").set(a, ConnectorConversationMessageListState(listOf(item)))
		shadowOf(a).clearNextStartedActivities()
		a.onSaveCopyClicked(item)
		Assert.assertNull(shadowOf(a).nextStartedActivityForResult)
		assertSnackbar(a, R.string.connector_file_save_missing)
		a.clearOwnedDownloads()
	}

	@Test fun rotationPreservesCacheAndWritesExactlyOnce() {
		val state = ConnectorSaveFileState()
		val a1 = buildActivity(state)
		val (file, item) = seed(a1, "archive.pdf")
		a1.onSaveCopyClicked(item)
		a1.clearOwnedDownloads()
		ConnectorConversationActivity.sweepOrphanedDownloads(a1.cacheDir)
		Assert.assertTrue(file.exists())

		buildActivity(state).apply {
			onSaveDocumentResult(ok)
			clearOwnedDownloads()
		}
		val a3 = buildActivity(state)
		a3.onSaveDocumentResult(ok)
		Assert.assertEquals(1, work.size)
		work.removeAt(0).run()
		Mockito.verify(resolver, Mockito.times(1)).openOutputStream(uri, "wt")
		Assert.assertArrayEquals("hello".toByteArray(), out.toByteArray())
		assertSnackbar(a3, R.string.connector_file_saved)
		Assert.assertFalse(file.parentFile!!.exists())
	}

	@Test fun shareSendsProviderUriWithReadGrant() {
		val a = buildActivity(ConnectorSaveFileState())
		val (file, item) = seed(a, "report.pdf")
		for (type in listOf(ConnectorMessageType.FILE, ConnectorMessageType.PHOTO)) {
			val row = item.copy(type = type)
			field("messageState").set(a, ConnectorConversationMessageListState(listOf(row)))
			val holder = bind(a, row)
			holder.itemView.performLongClick()
			val menu = holder.latestPopupMenu!!.menu
			Assert.assertEquals(
				a.getString(R.string.connector_conversation_share_file),
				menu.findItem(ACTION_SHARE_FILE).title,
			)
			menu.performIdentifierAction(ACTION_SHARE_FILE, 0)
			while (work.isNotEmpty()) work.removeAt(0).run()

			val chooser = shadowOf(a).nextStartedActivity
			Assert.assertEquals(Intent.ACTION_CHOOSER, chooser.action)
			val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
			Assert.assertEquals(Intent.ACTION_SEND, send.action)
			Assert.assertEquals("application/pdf", send.type)
			val stream = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
			Assert.assertEquals("content", stream.scheme)
			Assert.assertEquals("${a.packageName}.connector.fileprovider", stream.authority)
			Assert.assertEquals(stream, send.clipData!!.getItemAt(0).uri)
			val grant = Intent.FLAG_GRANT_READ_URI_PERMISSION
			Assert.assertEquals(grant, send.flags and grant)
			Assert.assertEquals(grant, chooser.flags and grant)
		}
		Assert.assertTrue(file.exists())
		a.clearOwnedDownloads()
	}

	@Test fun shareRefusesExecutableAndMissingFiles() {
		val a = buildActivity(ConnectorSaveFileState())
		val (file, item) = seed(a, "report.pdf")
		fun share(row: ConnectorConversationMessageItem) {
			field("messageState").set(a, ConnectorConversationMessageListState(listOf(row)))
			a.onShareFileClicked(row)
			while (work.isNotEmpty()) work.removeAt(0).run()
			Assert.assertNull(shadowOf(a).nextStartedActivity)
		}

		val apk = "application/vnd.android.package-archive"
		share(item.copy(attachment = item.attachment!!.copy(mimeType = apk)))
		// Disguised content is caught by the same byte sniffing that Open uses.
		file.writeBytes(byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte()))
		share(item)
		Assert.assertTrue(file.delete())
		share(item)
		assertSnackbar(a, R.string.connector_downloaded_file_unavailable)
		val state = field("messageState").get(a) as ConnectorConversationMessageListState
		Assert.assertEquals(ConnectorDownloadState.IDLE, state.messages.single().downloadState)
		a.clearOwnedDownloads()
	}

	@Test fun downloadedFilesListSavesACopyAfterRecheckingTheEntry() {
		val a = buildActivity(ConnectorSaveFileState())
		val (file, item) = seed(a, "report.pdf")
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		field("connector").set(a, connector)
		fun chooseSave(beforeChoice: () -> Unit = {}) {
			shadowOf(a).clearNextStartedActivities()
			a.showDownloadedFiles()
			shadowOf(android.os.Looper.getMainLooper()).idle()
			val dialog = a.activeDownloadedFilesDialog!!
			val row = dialog.listView!!.getChildAt(0) as android.view.ViewGroup
			val save = row.getChildAt(1) as android.widget.Button
			Assert.assertEquals(a.getString(R.string.connector_file_save_copy), save.text)
			beforeChoice()
			save.performClick()
			shadowOf(android.os.Looper.getMainLooper()).idle()
			Assert.assertFalse(dialog.isShowing)
		}
		fun started() = shadowOf(a).nextStartedActivityForResult

		chooseSave()
		Assert.assertEquals(Intent.ACTION_CREATE_DOCUMENT, started()!!.intent.action)
		a.onSaveDocumentResult(ok)
		while (work.isNotEmpty()) work.removeAt(0).run()
		Assert.assertArrayEquals("hello".toByteArray(), out.toByteArray())
		assertSnackbar(a, R.string.connector_file_saved)

		a.saveFileSnackbar = null
		chooseSave()
		Assert.assertNotNull(started())
		a.onSaveDocumentResult(cancel)
		Assert.assertTrue(work.isEmpty())
		Assert.assertNull(a.saveFileSnackbar)
		Assert.assertFalse(a.saveFile.isBusy)

		chooseSave { field("threadId").set(a, "!other:example.org") }
		Assert.assertNull(started())
		field("threadId").set(a, item.connectorThreadId)

		chooseSave { field("connector").set(a, Mockito.mock(ReadOnlyConnector::class.java)) }
		Assert.assertNull(started())
		field("connector").set(a, connector)

		chooseSave { Assert.assertTrue(file.delete()) }
		Assert.assertNull(started())
		Assert.assertEquals(
			a.getString(R.string.connector_downloaded_file_unavailable),
			org.robolectric.shadows.ShadowToast.getTextOfLatestToast(),
		)
		val state = field("messageState").get(a) as ConnectorConversationMessageListState
		Assert.assertEquals(ConnectorDownloadState.IDLE, state.messages.single().downloadState)
		a.clearOwnedDownloads()
	}

	@Config(qualifiers = "w320dp-h640dp")
	@Test
	fun downloadedFilesRowTargetsAreReachableWithDpad() {
		val a = buildActivity(ConnectorSaveFileState())
		seed(a, "report.pdf")
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		field("connector").set(a, connector)
		val looper = shadowOf(android.os.Looper.getMainLooper())
		fun press(vararg keys: Int) {
			val dialog = a.activeDownloadedFilesDialog!!
			for (key in keys) {
				dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
				dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
				looper.idle()
			}
		}
		fun showWithLabelFocused(): android.view.ViewGroup {
			a.showDownloadedFiles()
			looper.idle()
			val list = a.activeDownloadedFilesDialog!!.listView!!
			val row = list.getChildAt(0) as android.view.ViewGroup
			androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
				.setInTouchMode(false)
			Assert.assertTrue(row.getChildAt(0).requestFocus())
			return row
		}

		val row = showWithLabelFocused()
		Assert.assertEquals("label has the full row width", row.width, row.getChildAt(0).width)
		press(KeyEvent.KEYCODE_DPAD_DOWN)
		Assert.assertTrue(row.getChildAt(1).isFocused)
		press(KeyEvent.KEYCODE_DPAD_CENTER)
		Assert.assertEquals(
			Intent.ACTION_CREATE_DOCUMENT,
			shadowOf(a).nextStartedActivityForResult!!.intent.action,
		)
		a.onSaveDocumentResult(cancel)

		shadowOf(a).clearNextStartedActivities()
		showWithLabelFocused()
		press(KeyEvent.KEYCODE_DPAD_CENTER)
		Assert.assertNull(a.activeDownloadedFilesDialog)
		Assert.assertNull(shadowOf(a).nextStartedActivityForResult)
		Assert.assertEquals("opening was queued", 1, work.size)

		val (fileA, itemA) = seed(a, "alpha.pdf", "\$m1")
		val (fileB, itemB) = seed(a, "beta.pdf", "\$m2")
		field("messageState").set(a, ConnectorConversationMessageListState(listOf(itemA, itemB)))
		val multiRow = showWithLabelFocused()
		repeat(5) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
		val nextRow = a.activeDownloadedFilesDialog!!.listView!!.getChildAt(1)
		Assert.assertTrue((nextRow as android.view.ViewGroup).getChildAt(0).isFocused)
		press(KeyEvent.KEYCODE_DPAD_UP)
		Assert.assertTrue(multiRow.getChildAt(4).isFocused)
		press(KeyEvent.KEYCODE_DPAD_UP)
		Assert.assertTrue(multiRow.getChildAt(3).isFocused)
		press(KeyEvent.KEYCODE_DPAD_CENTER)
		Assert.assertFalse(fileB.exists())
		Assert.assertTrue(fileA.exists())
		val refreshed = a.activeDownloadedFilesDialog!!.listView!!
		Assert.assertEquals(1, refreshed.count)
		Assert.assertTrue(refreshed.adapter.getItem(0).toString().startsWith("alpha.pdf"))
		Assert.assertTrue((refreshed.getChildAt(0) as android.view.ViewGroup).getChildAt(0).isFocused)
		a.clearOwnedDownloads()
	}

	@Test fun downloadedFilesRemoveDeletesCacheAndHandlesRecheckMissingAndFailure() {
		val a = buildActivity(ConnectorSaveFileState())
		val (fileA, itemA) = seed(a, "alpha.pdf", "\$m1")
		val (fileB, itemB) = seed(a, "beta.pdf", "\$m2")
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		field("connector").set(a, connector)
		field("messageState").set(a, ConnectorConversationMessageListState(listOf(itemA, itemB)))
		val looper = shadowOf(android.os.Looper.getMainLooper())
		fun messages() = (field("messageState").get(a) as ConnectorConversationMessageListState).messages
		fun clickRemove(rowIndex: Int = 0) {
			val row = a.activeDownloadedFilesDialog!!.listView!!.getChildAt(rowIndex)
				as android.view.ViewGroup
			(row.getChildAt(3) as android.widget.Button).performClick()
			looper.idle()
		}

		// Current-session recheck: room change, connector change, and disabled connector are no-ops.
		for (breakSession in listOf(
			{ field("threadId").set(a, "!other:example.org") },
			{ field("connector").set(a, Mockito.mock(ReadOnlyConnector::class.java)) },
			{ Mockito.`when`(connector.isEnabled()).thenReturn(false) },
		)) {
			ShadowToast.reset()
			a.showDownloadedFiles()
			looper.idle()
			breakSession()
			clickRemove()
			Assert.assertNull(a.activeDownloadedFilesDialog)
			Assert.assertTrue(fileB.exists())
			Assert.assertEquals(ConnectorDownloadState.DOWNLOADED, messages()[1].downloadState)
			Assert.assertNull(ShadowToast.getTextOfLatestToast())
			field("threadId").set(a, itemA.connectorThreadId)
			field("connector").set(a, connector)
			Mockito.`when`(connector.isEnabled()).thenReturn(true)
		}

		// Deletion failure keeps file, message state, and dialog row.
		a.showDownloadedFiles()
		looper.idle()
		val dialogList = a.activeDownloadedFilesDialog!!.listView!!
		val removeBtn = (dialogList.getChildAt(0) as android.view.ViewGroup).getChildAt(3)
			as android.widget.Button
		Assert.assertEquals(a.getString(R.string.connector_downloaded_remove), removeBtn.text)
		Assert.assertEquals(
			a.getString(R.string.connector_downloaded_remove_description, dialogList.adapter.getItem(0)),
			removeBtn.contentDescription,
		)
		a.deleteDownloadedFile = { false }
		clickRemove()
		Assert.assertTrue(fileB.exists())
		Assert.assertEquals(ConnectorDownloadState.DOWNLOADED, messages()[1].downloadState)
		assertToast(a, R.string.connector_downloaded_remove_failed)
		Assert.assertEquals(2, dialogList.count)
		a.deleteDownloadedFile = { it.delete() }

		// Missing file resets state and refreshes the open list to the remaining entry.
		Assert.assertTrue(fileB.delete())
		clickRemove()
		assertToast(a, R.string.connector_downloaded_file_unavailable)
		Assert.assertEquals(ConnectorDownloadState.IDLE, messages()[1].downloadState)
		Assert.assertNull(messages()[1].downloadedFile)
		Assert.assertEquals(1, dialogList.count)
		Assert.assertTrue(dialogList.adapter.getItem(0).toString().startsWith("alpha.pdf"))

		// Removing the last app-private copy deletes it, resets state, and dismisses the dialog.
		clickRemove()
		Assert.assertFalse(fileA.exists())
		Assert.assertFalse(fileA.parentFile!!.exists())
		Assert.assertEquals(ConnectorDownloadState.IDLE, messages()[0].downloadState)
		Assert.assertNull(messages()[0].downloadedFile)
		assertToast(a, R.string.connector_downloaded_removed)
		Assert.assertNull(a.activeDownloadedFilesDialog)

		// Files outside the app-private download cache are never deleted.
		val outside = File(a.filesDir, "saved-copy.pdf").apply { writeText("keep") }
		val outsideItem = itemA.copy(
			connectorMessageId = "\$m3",
			downloadState = ConnectorDownloadState.DOWNLOADED,
			downloadedFile = outside,
		)
		field("messageState").set(a, ConnectorConversationMessageListState(listOf(outsideItem)))
		a.showDownloadedFiles()
		looper.idle()
		clickRemove()
		Assert.assertTrue(outside.exists())
		Assert.assertEquals(ConnectorDownloadState.DOWNLOADED, messages().single().downloadState)
		assertToast(a, R.string.connector_downloaded_remove_failed)
		outside.delete()
		a.clearOwnedDownloads()
	}

	private fun bind(
		a: ConnectorConversationActivity,
		item: ConnectorConversationMessageItem,
	): ConnectorConversationAdapter.MessageViewHolder {
		val adapter = ConnectorConversationAdapter(onCopyClicked = {})
		adapter.onShareFileClicked = a::onShareFileClicked
		val parent = android.widget.FrameLayout(a)
		val holder = adapter.onCreateViewHolder(parent, 0)
			as ConnectorConversationAdapter.MessageViewHolder
		parent.addView(holder.itemView)
		holder.onShareFileClicked = a::onShareFileClicked
		holder.onSaveCopyClicked = a::onSaveCopyClicked
		holder.bind(item)
		return holder
	}

	private fun buildActivity(state: ConnectorSaveFileState): ConnectorConversationActivity {
		observer?.let(state.result::removeObserver)
		val a = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		a.setTheme(R.style.BriarTheme)
		val list = org.briarproject.briar.android.view.BriarRecyclerView(a)
		list.setLayoutManager(androidx.recyclerview.widget.LinearLayoutManager(a))
		val root = android.widget.FrameLayout(a).apply { id = android.R.id.content }
		root.addView(list)
		val btn = android.widget.ImageButton(a)
		mapOf(
			"list" to list, "composeBar" to root, "composeText" to android.widget.EditText(a),
			"attachButton" to btn, "fileButton" to btn, "findCount" to TextView(a),
			"findPrevious" to btn, "findNext" to btn,
			"sourceName" to "Matrix", "threadId" to "!room:example.org",
		).forEach { (k, v) -> field(k).set(a, v) }
		a.ioExecutor = Executor { work.add(it) }
		a.saveFile = state
		a.saveFileContentResolver = resolver
		observer = androidx.lifecycle.Observer<ConnectorCachedFileCopy.Result?> { a.onSaveFileResult(it) }
			.also(state.result::observeForever)
		return a
	}

	@Suppress("UNCHECKED_CAST")
	private fun seed(
		a: ConnectorConversationActivity,
		name: String,
		messageId: String = "\$m1",
	): Pair<File, ConnectorConversationMessageItem> {
		val base = ConnectorConversationActivity.ATTACHMENTS_DIR_NAME
		val dir = File(a.cacheDir, "$base/s${name.hashCode()}").apply { mkdirs() }
		val file = File(dir, "cached").apply { writeText("hello") }
		val meta = org.briarproject.briar.api.connector
			.ConnectorAttachmentMetadata(name, "application/pdf", 5L, "mxc://e/1")
		val item = ConnectorConversationMessageItem(
			org.briarproject.briar.api.connector.ConnectorSources.MATRIX, "!room:example.org",
			messageId, 1_000L, false, name,
			org.briarproject.briar.api.connector.ConnectorMessageType.FILE,
			attachment = meta, downloadState = ConnectorDownloadState.DOWNLOADED, downloadedFile = file,
		)
		a.ownedDownloadDirs.add(dir)
		(field("downloadDirs").get(a) as MutableMap<String, File>)[item.stableId] = dir
		(field("activeProcessDownloadDirs").get(null) as MutableSet<File>).add(dir)
		field("messageState").set(a, ConnectorConversationMessageListState(listOf(item)))
		return file to item
	}

	private fun assertSnackbar(a: ConnectorConversationActivity, res: Int) {
		val id = com.google.android.material.R.id.snackbar_text
		Assert.assertEquals(a.getString(res), a.saveFileSnackbar!!.view.findViewById<TextView>(id).text)
	}

	private fun assertToast(a: ConnectorConversationActivity, res: Int) =
		Assert.assertEquals(a.getString(res), ShadowToast.getTextOfLatestToast())

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
