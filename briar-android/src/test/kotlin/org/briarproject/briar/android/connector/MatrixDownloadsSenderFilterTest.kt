package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
// Tall enough to lay out every row with its stacked actions.
@Config(sdk = [21], application = Application::class, qualifiers = "h2000dp")
class MatrixDownloadsSenderFilterTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val room = "!room:example.org"
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var dir: File
	private lateinit var items: List<ConnectorConversationMessageItem>

	@Before fun setUp() {
		val app = RuntimeEnvironment.getApplication()
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		activity.saveFile = ConnectorSaveFileState()
		activity.ioExecutor = Executor { it.run() }
		val base = ConnectorConversationActivity.ATTACHMENTS_DIR_NAME
		dir = File(activity.cacheDir, "$base/sender").apply { mkdirs() }
		// Listed newest first: mine.txt, blank.txt, bob.txt, alice.txt.
		items = listOf(
			item("alice.txt", 0, "Alice\u202E \n Smith"),
			item("bob.txt", 1, "Bob"),
			item("blank.txt", 2, " \u200B "),
			item("mine.txt", 3, "Alice Smith", outgoing = true),
		)
		val list = org.briarproject.briar.android.view.BriarRecyclerView(activity)
		list.setLayoutManager(androidx.recyclerview.widget.LinearLayoutManager(activity))
		val button = android.widget.ImageButton(activity)
		mapOf(
			"list" to list, "composeBar" to android.widget.FrameLayout(activity),
			"composeText" to EditText(activity), "attachButton" to button, "fileButton" to button,
			"findCount" to TextView(activity), "findPrevious" to button, "findNext" to button,
			"sourceName" to "Matrix", "threadId" to room, "connector" to connector,
			"messageState" to ConnectorConversationMessageListState(items),
		).forEach { (name, value) -> field(name).set(activity, value) }
		activity.showDownloadedFiles()
		idle()
	}

	@After fun tearDown() = check(dir.deleteRecursively())

	@Test fun filterMatchesTheNameOrTheSenderShownOnTheRow() {
		filter(" alice SMITH ")
		assertRows("alice.txt")
		filter("bo")
		assertRows("bob.txt")
		filter("mine")
		assertRows("mine.txt")
		filter("")
		assertRows("mine.txt", "blank.txt", "bob.txt", "alice.txt")
		filter("carol")
		assertRows()
		assertEquals(View.VISIBLE, dialog().findViewById<View>(android.R.id.empty)!!.visibility)
	}

	@Test fun rowActionsUseTheRowFoundBySender() {
		filter("smith")
		button(1).performClick()
		idle()
		val picker = shadowOf(activity).nextStartedActivityForResult.intent
		assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.action)
		assertEquals("alice.txt", picker.getStringExtra(Intent.EXTRA_TITLE))
		activity.showDownloadedFiles()
		idle()
		filter("bob")
		button(3).performClick()
		idle()
		assertEquals(listOf(true, false, true, true), items.map { it.downloadedFile!!.exists() })
		assertRows()
		filter("")
		assertRows("mine.txt", "blank.txt", "alice.txt")
	}

	private fun item(name: String, index: Int, sender: String, outgoing: Boolean = false) =
		ConnectorConversationMessageItem(
			ConnectorSources.MATRIX, room, "\$m$index", 1_000L + index, outgoing, name,
			ConnectorMessageType.FILE,
			sender = sender,
			attachment = ConnectorAttachmentMetadata(name, "text/plain", 9L, "mxc://a/$index"),
			downloadState = ConnectorDownloadState.DOWNLOADED,
			downloadedFile = File(dir, name).apply { writeText("synthetic") },
		)

	private fun dialog() = activity.activeDownloadedFilesDialog!!

	private fun filter(query: String) {
		dialog().findViewById<EditText>(android.R.id.edit)!!.setText(query)
		idle()
	}

	private fun button(target: Int) =
		(dialog().listView!!.getChildAt(0) as ViewGroup).getChildAt(target) as Button

	private fun assertRows(vararg names: String) {
		val adapter = dialog().listView!!.adapter
		val shown = (0 until adapter.count)
			.map { adapter.getItem(it).toString().substringBefore(".txt") + ".txt" }
		assertEquals(names.toList(), shown)
	}

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
