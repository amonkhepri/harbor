package org.briarproject.briar.android.connector

import android.app.Application
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorPoll
import org.briarproject.briar.api.connector.ConnectorPollAnswer
import org.briarproject.briar.api.connector.ConnectorPollResponder
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.ErrorKind
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.withSettings
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers.setField
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixPollVoteTest {

	private val poll = ConnectorPoll(
		listOf(
			ConnectorPollAnswer("Pizza", 1, "a", isOwn = true),
			ConnectorPollAnswer("Sushi", 0, "b"),
		),
		isEnded = false,
		isSingleChoice = true,
	)
	private val item = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX,
		"room",
		"\$poll",
		1_000L,
		false,
		"Lunch?",
		ConnectorMessageType.POLL,
		poll = poll,
	)

	private val pending = mutableListOf<Runnable>()
	private val connector = mock(
		ReadOnlyConnector::class.java,
		withSettings().extraInterfaces(ConnectorPollResponder::class.java),
	)

	@After
	fun tearDown() = FakeMatrixSdkState.reset()

	@Test
	fun `a response reaches the SDK and rejection and expiry fail`() {
		var expired = 0
		val client = ReflectiveMatrixHomeserverDiscoveryClient(discoveryTimeoutMs = 1_000L)
		client.setOnSessionExpiredListener { expired++ }
		client.login("https://matrix.example.org", "alice", "swordfish")
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		fun vote() = client.sendPollResponse("!room:example.org", "\$poll", "b\"")

		assertTrue(vote())
		val type = "org.matrix.msc3381.poll.response"
		val relation = """"m.relates_to":{"rel_type":"m.reference","event_id":"${'$'}poll"}"""
		val content = """{$relation,"$type":{"answers":["b\u0022"]}}"""
		assertEquals(listOf(type to content), FakeMatrixSdkState.rawSends)
		FakeMatrixSdkState.sendFailureToThrow = ClientException.Generic("rejected", "rejected")
		assertFalse(vote())
		assertEquals(0, expired)
		FakeMatrixSdkState.sendFailureToThrow =
			ClientException.MatrixApi(ErrorKind.UnknownToken, "M_UNKNOWN_TOKEN", "", "")
		assertFalse(vote())
		assertEquals(1, expired)
	}

	@Test
	fun `only open single-choice polls offer a vote`() {
		val context = RuntimeEnvironment.getApplication()
		context.setTheme(R.style.BriarTheme)
		val rows = listOf(
			poll,
			poll.copy(isEnded = true),
			poll.copy(isSingleChoice = false),
		).mapIndexed { index, each -> item.copy(connectorMessageId = "$index", poll = each) }
		val adapter = ConnectorConversationAdapter()
		adapter.submitList(rows.map { ConnectorConversationRow.Message(it) })
		fun buttons() = rows.indices.map { index ->
			val type = adapter.getItemViewType(index)
			val holder = adapter.onCreateViewHolder(FrameLayout(context), type)
			adapter.onBindViewHolder(holder, index)
			holder.itemView.findViewById<View>(R.id.connectorPollVote).visibility
		}

		assertEquals(listOf(View.GONE, View.GONE, View.GONE), buttons())
		adapter.onPollVoteClicked = {}
		assertEquals(listOf(View.VISIBLE, View.GONE, View.GONE), buttons())
	}

	@Test
	fun `a changed vote is sent once and a rejected one can be retried`() {
		val activity = attach()
		val responder = connector as ConnectorPollResponder
		`when`(responder.sendPollResponse("room", "\$poll", "b")).thenReturn(false, true)

		activity.pick(1)
		assertEquals(1, pending.size)
		// While that vote is in flight no second picker opens.
		val shown = ShadowDialog.getShownDialogs().size
		activity.onPollVoteClicked(item)
		assertEquals(shown, ShadowDialog.getShownDialogs().size)

		pending.removeAt(0).run()
		ShadowLooper.idleMainLooper()
		activity.snackbarAction(R.string.connector_conversation_retry_refresh).performClick()
		pending.removeAt(0).run()
		ShadowLooper.idleMainLooper()

		assertTrue(pending.isEmpty())
		verify(responder, times(2)).sendPollResponse("room", "\$poll", "b")
	}

	@Test
	fun `an ended poll is not answered and session loss offers reconnect`() {
		val activity = attach()
		activity.onPollVoteClicked(item)
		val dialog = ShadowDialog.getLatestDialog() as AlertDialog
		activity.messageState = ConnectorConversationMessageListState(
			messages = listOf(item.copy(poll = poll.copy(isEnded = true))),
		)
		dialog.listView.performItemClick(null, 1, 1L)
		ShadowLooper.idleMainLooper()
		assertTrue(pending.isEmpty())
		assertNotNull(activity.getReactionFailedSnackbar())

		activity.messageState = ConnectorConversationMessageListState()
		activity.pick(1)
		`when`(connector.isSessionExpired()).thenReturn(true)
		pending.removeAt(0).run()
		ShadowLooper.idleMainLooper()
		activity.snackbarAction(R.string.connector_reconnect)
	}

	private fun ConnectorConversationActivity.pick(index: Int) {
		onPollVoteClicked(item)
		val dialog = ShadowDialog.getLatestDialog() as AlertDialog
		dialog.listView.performItemClick(null, index, index.toLong())
		ShadowLooper.idleMainLooper()
	}

	private fun ConnectorConversationActivity.snackbarAction(label: Int): Button {
		val action = getReactionFailedSnackbar()!!.view
			.findViewById<Button>(com.google.android.material.R.id.snackbar_action)
		assertEquals(getString(label), action.text.toString())
		return action
	}

	private fun attach(): ConnectorConversationActivity {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val list = BriarRecyclerView(activity)
		FrameLayout(activity).apply { id = android.R.id.content }.addView(list)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		mapOf(
			"list" to list,
			"connector" to connector,
			"pollResponder" to connector,
			"sourceName" to "Matrix",
			"threadId" to "room",
		).forEach { (name, value) -> setField(activity, name, value) }
		activity.ioExecutor = Executor { pending.add(it) }
		return activity
	}
}
