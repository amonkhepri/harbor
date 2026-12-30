package org.briarproject.briar.android.connector

import android.app.Application
import android.widget.FrameLayout
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.matrix.MatrixSetupActivity
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers.setField

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixSenderChatTest {
	private val activity = run {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		Robolectric.buildActivity(ConnectorConversationActivity::class.java).get().apply {
			setTheme(R.style.BriarTheme)
		}
	}
	private val adapter = ConnectorConversationAdapter()
	private val incoming = messageForConfirmation("latest").copy(
		isOutgoing = false,
		connectorSource = ConnectorSources.MATRIX,
		senderId = "@alice:example.org",
	)

	init {
		val connector = mock(ReadOnlyConnector::class.java)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		setField(activity, "connector", connector)
		setField(activity, "threadId", incoming.connectorThreadId)
		setField(activity, "adapter", adapter)
		activity.bindDirectChatAction()
	}

	/** Long-presses the row and returns its view holder. */
	private fun open(
		item: ConnectorConversationMessageItem,
	): ConnectorConversationAdapter.MessageViewHolder {
		adapter.submitList(listOf(ConnectorConversationRow.Message(item)))
		val parent = FrameLayout(activity)
		val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
			as ConnectorConversationAdapter.MessageViewHolder
		parent.addView(holder.itemView)
		adapter.onBindViewHolder(holder, 0)
		holder.itemView.performLongClick()
		return holder
	}

	private fun ConnectorConversationAdapter.MessageViewHolder.entry() =
		latestPopupMenu?.menu?.findItem(
			ConnectorConversationAdapter.MessageViewHolder.ACTION_START_DIRECT_CHAT,
		)

	private fun ConnectorConversationAdapter.MessageViewHolder.choose() {
		latestPopupMenu!!.menu.performIdentifierAction(entry()!!.itemId, 0)
	}

	private fun startedUserId(): String? = shadowOf(activity).nextStartedActivity?.let {
		assertEquals(MatrixSetupActivity::class.java.name, it.component?.className)
		it.getStringExtra(MatrixSetupActivity.EXTRA_DIRECT_CHAT_USER_ID)
	}

	@Test fun incomingSenderOpensPrefilledDirectChat() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val holder = open(incoming)
		assertEquals("Start direct chat", holder.entry()?.title.toString())
		assertNull(startedUserId())
		holder.choose()
		assertEquals("@alice:example.org", startedUserId())
	}

	@Test fun ownEchoDeletedAndInvalidSendersHaveNoEntry() {
		val ineligible = listOf(
			incoming.copy(isOutgoing = true),
			incoming.copy(localEchoStatus = ConnectorLocalEchoStatus.PENDING),
			incoming.copy(localEchoStatus = ConnectorLocalEchoStatus.FAILED),
			incoming.copy(type = ConnectorMessageType.DELETED),
			incoming.copy(senderId = null),
			incoming.copy(senderId = ""),
			incoming.copy(senderId = "alice"),
			incoming.copy(senderId = "@alice"),
			incoming.copy(senderId = "@al ice:example.org"),
		)
		ineligible.forEach { assertNull(it.toString(), open(it).entry()) }
	}

	@Test fun menuLeftOpenAcrossRoomSwitchDoesNothing() {
		assumeTrue(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		val holder = open(incoming)
		setField(activity, "threadId", "other")
		holder.choose()
		assertNull(startedUserId())
	}

	@Test fun defaultOffBuildHasNoEntry() {
		assumeFalse(BuildConfig.MATRIX_CONNECTOR_ENABLED)
		assertNull(adapter.onStartDirectChatClicked)
		assertNull(open(incoming).entry())
	}
}
