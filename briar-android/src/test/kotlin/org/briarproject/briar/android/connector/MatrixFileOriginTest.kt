package org.briarproject.briar.android.connector

import android.app.Application
import android.os.Looper
import android.view.ViewGroup
import android.widget.Button
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.briarproject.briar.R
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
import org.robolectric.shadows.ShadowToast
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class MatrixFileOriginTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val room = "!room:example.org"
	private val timeline = Mockito.mock(
		org.briarproject.briar.android.view.BriarRecyclerView::class.java,
	)
	private lateinit var activity: ConnectorConversationActivity
	private lateinit var file: File
	private lateinit var item: ConnectorConversationMessageItem

	@Before fun setUp() {
		val app = RuntimeEnvironment.getApplication()
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val connector = Mockito.mock(ReadOnlyConnector::class.java)
		Mockito.`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		Mockito.`when`(connector.isEnabled()).thenReturn(true)
		field("list").set(activity, timeline)
		field("threadId").set(activity, room)
		field("connector").set(activity, connector)
		file = File.createTempFile("origin", ".pdf", activity.cacheDir)
		item = ConnectorConversationMessageItem(
			ConnectorSources.MATRIX, room, "\$m1", 1_000L, false, "report.pdf",
			ConnectorMessageType.FILE,
			attachment = ConnectorAttachmentMetadata(
				"report.pdf",
				"application/pdf",
				9L,
				"mxc://example.org/1",
			),
			downloadState = ConnectorDownloadState.DOWNLOADED, downloadedFile = file,
		)
	}

	@After fun tearDown() {
		file.delete()
	}

	@Test fun sameNameAfterReorderJumpsToSelectedEventIncludingDayHeader() {
		val other = item.copy(connectorMessageId = "other")
		val button = openFirstAction(other, item)
		show(item, other)
		submit(item, other)
		button.performClick()
		shadowOf(Looper.getMainLooper()).idle()
		Mockito.verify(timeline).scrollToPosition(1)
		assertNull(activity.activeDownloadedFilesDialog)
		assertNull(shadowOf(activity).nextStartedActivity)
	}

	@Test fun missingOriginalDoesNotOpenNamesakeEvenWithStaleAdapter() {
		val other = item.copy(connectorMessageId = "other")
		val button = openFirstAction(other, item)
		submit(other, item)
		show(other, item.copy(connectorThreadId = "!elsewhere:example.org"))
		button.performClick()
		Mockito.verify(timeline, Mockito.never()).scrollToPosition(Mockito.anyInt())
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals(
			activity.getString(R.string.connector_downloaded_message_missing),
			ShadowToast.getTextOfLatestToast(),
		)
	}

	private fun submit(vararg items: ConnectorConversationMessageItem) {
		val adapter = field("adapter").get(activity) as ConnectorConversationAdapter
		adapter.submitList(items.toList().toTimelineRows())
	}

	private fun openFirstAction(vararg items: ConnectorConversationMessageItem): Button {
		show(*items)
		activity.showDownloadedFiles()
		shadowOf(Looper.getMainLooper()).idle()
		val row = activity.activeDownloadedFilesDialog!!.listView!!.getChildAt(0) as ViewGroup
		return (0 until row.childCount).map { row.getChildAt(it) }.filterIsInstance<Button>()
			.single { it.text == activity.getString(R.string.connector_downloaded_show) }
	}

	private fun show(vararg items: ConnectorConversationMessageItem) =
		field("messageState").set(activity, ConnectorConversationMessageListState(items.toList()))

	private fun field(name: String) =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
}
