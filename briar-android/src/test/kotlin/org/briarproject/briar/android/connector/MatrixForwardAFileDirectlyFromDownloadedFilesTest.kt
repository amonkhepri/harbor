package org.briarproject.briar.android.connector

import android.app.Application
import android.content.DialogInterface
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.recyclerview.widget.LinearLayoutManager
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito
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
class MatrixForwardAFileDirectlyFromDownloadedFilesTest {
	@get:Rule val rule = InstantTaskExecutorRule()

	@get:Rule val folder = TemporaryFolder()

	private val room = "!source:example.org"
	private val target = ConnectorThread(
		ConnectorSources.MATRIX, "!target:example.org", "Target", 1_000, "", false,
		ConnectorMessageType.TEXT,
	)
	private val sent = mutableListOf<String>()
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var small: ConnectorConversationMessageItem
	private lateinit var large: ConnectorConversationMessageItem

	@Before fun setUp() {
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val list = BriarRecyclerView(activity)
		list.setLayoutManager(LinearLayoutManager(activity))
		val root = FrameLayout(activity).apply { id = android.R.id.content }
		root.addView(list)
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		Mockito.`when`(connector.isAuthorized()).thenReturn(true)
		Mockito.`when`(connector.getRecentThreads(Mockito.anyInt())).thenReturn(listOf(target))
		val textSender = Mockito.mock(ConnectorTextSender::class.java)
		val fileSender = object : ConnectorFileSender {
			override fun prepareFileSend(threadId: String) =
				ConnectorFileSender.PreparedFileSend { bytes, name, _ ->
					sent.add("$threadId $name ${bytes.size}")
				}
		}
		val button = ImageButton(activity)
		mapOf(
			"list" to list, "composeBar" to root, "composeText" to EditText(activity),
			"attachButton" to button, "fileButton" to button,
			"findCount" to TextView(activity), "findPrevious" to button, "findNext" to button,
			"sourceName" to "Matrix", "threadId" to room, "connector" to connector,
			"textSender" to textSender, "fileSender" to fileSender,
		).forEach { (name, value) -> field(name).set(activity, value) }
		activity.ioExecutor = Executor { it.run() }
		small = item("\$small", "small.pdf", 3)
		large = item("\$large", "large.pdf", 30)
		// Listed newest first, so the unsorted order is small, then large.
		show(large, small)
	}

	@Test fun sortedSelectionForwardsTheChosenRow() {
		activity.showDownloadedFiles()
		idle()
		val header = activity.activeDownloadedFilesDialog!!.findViewById<EditText>(android.R.id.edit)!!
		largestFirst(header.parent as ViewGroup).isChecked = true
		idle()
		val forward = forwardButton()
		assertEquals(activity.getString(R.string.connector_conversation_forward), forward.text)
		assertTrue(forward.contentDescription.startsWith("Forward large.pdf"))
		forward.performClick()
		idle()
		assertNull(activity.activeDownloadedFilesDialog)

		pickTarget()
		assertTrue(sent.isEmpty())
		click(DialogInterface.BUTTON_POSITIVE)

		assertEquals(listOf("${target.threadId} large.pdf 30"), sent)
	}

	@Test fun vanishedCacheOpensNoPicker() {
		activity.showDownloadedFiles()
		idle()
		val forward = forwardButton()
		assertTrue(small.downloadedFile!!.delete())
		forward.performClick()
		idle()

		assertNull(activity.getActiveForwardDialog())
		assertTrue(sent.isEmpty())
		assertEquals(
			activity.getString(R.string.connector_downloaded_file_unavailable),
			ShadowToast.getTextOfLatestToast(),
		)
		val state = field("messageState").get(activity) as ConnectorConversationMessageListState
		assertEquals(
			ConnectorDownloadState.IDLE,
			state.messages.single { it.stableId == small.stableId }.downloadState,
		)
	}

	@Test fun cancelledTargetSendsNothing() {
		activity.showDownloadedFiles()
		idle()
		forwardButton().performClick()
		idle()
		click(DialogInterface.BUTTON_NEGATIVE)

		assertTrue(sent.isEmpty())
	}

	@Test fun noForwardActionWithoutASender() {
		field("textSender").set(activity, null)
		activity.showDownloadedFiles()
		idle()

		val row = firstRow()
		val forward = activity.getString(R.string.connector_conversation_forward)
		assertTrue((1 until row.childCount).none { (row.getChildAt(it) as Button).text == forward })
	}

	private fun firstRow() =
		activity.activeDownloadedFilesDialog!!.listView!!.getChildAt(0) as ViewGroup

	private fun forwardButton() = firstRow().let { it.getChildAt(it.childCount - 1) as Button }

	private fun largestFirst(group: ViewGroup): CheckBox =
		(0 until group.childCount).map(group::getChildAt).filterIsInstance<CheckBox>().single()

	private fun dialog(): AlertDialog = activity.getActiveForwardDialog()!!

	private fun pickTarget() {
		val list = dialog().findViewById<ListView>(android.R.id.list)!!
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		idle()
	}

	private fun click(which: Int) {
		dialog().getButton(which).performClick()
		idle()
	}

	private fun idle() = shadowOf(Looper.getMainLooper()).idle()

	private fun item(id: String, name: String, size: Int) = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX, room, id, 1_000L, false, name, ConnectorMessageType.FILE,
		attachment = ConnectorAttachmentMetadata(name, "application/pdf"),
		downloadState = ConnectorDownloadState.DOWNLOADED,
		downloadedFile = File(folder.root, name).apply { writeBytes(ByteArray(size)) },
	)

	private fun show(vararg items: ConnectorConversationMessageItem) =
		field("messageState").set(activity, ConnectorConversationMessageListState(items.toList()))

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
