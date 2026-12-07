package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Intent
import androidx.appcompat.view.menu.MenuBuilder
import org.briarproject.briar.android.Localizer
import org.junit.Before
import org.robolectric.RuntimeEnvironment
import org.briarproject.briar.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.robolectric.Shadows.shadowOf
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorConversationShareTest {
	@Before
	fun setUp() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
	}

	@Test
	fun menuContainsShareAction() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val menu = MenuBuilder(activity)
		activity.menuInflater.inflate(R.menu.connector_conversation_actions, menu)
		assertNotNull(menu.findItem(R.id.action_share_connector_room))
	}

	@Test
	fun menuWiringSharesOnlyMatrixRooms() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val menu = MenuBuilder(activity)
		activity.menuInflater.inflate(R.menu.connector_conversation_actions, menu)
		val item = menu.findItem(R.id.action_share_connector_room)
		setField(activity, "threadId", "!room:example.org")
		activity.onPrepareOptionsMenu(menu)
		assertFalse(item.isVisible)
		setField(activity, "connector", MatrixConnector())
		setField(activity, "roomAlias", "#friends:example.org")
		activity.onPrepareOptionsMenu(menu)
		assertTrue(item.isVisible)
		assertTrue(activity.onOptionsItemSelected(item))
		val chooser = shadowOf(activity).nextStartedActivity
		assertEquals(Intent.ACTION_CHOOSER, chooser.action)
		val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
		assertEquals(Intent.ACTION_SEND, send.action)
		assertEquals("text/plain", send.type)
		assertEquals(
			"https://matrix.to/#/%23friends%3Aexample.org",
			send.getStringExtra(Intent.EXTRA_TEXT),
		)
	}

	private fun setField(activity: ConnectorConversationActivity, name: String, value: Any?) {
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply {
			isAccessible = true
			set(activity, value)
		}
	}

	private class MatrixConnector : ReadOnlyConnector {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) =
			emptyList<org.briarproject.briar.api.connector.ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())
	}

	@Test
	fun shareIntentUsesAliasOrFallsBackToRoomId() {
		val roomId = "!room:example.org"
		for ((alias, expected) in listOf(
			"#friends:example.org" to "https://matrix.to/#/%23friends%3Aexample.org",
			null to "https://matrix.to/#/!room%3Aexample.org",
			"" to "https://matrix.to/#/!room%3Aexample.org",
			"#:server" to "https://matrix.to/#/!room%3Aexample.org",
			"#room:" to "https://matrix.to/#/!room%3Aexample.org",
			"#room::server" to "https://matrix.to/#/!room%3Aexample.org",
			"#room\u200b:server" to "https://matrix.to/#/!room%3Aexample.org",
		)) {
			val intent = ConnectorConversationActivity.roomShareIntent(roomId, alias)
			assertEquals(Intent.ACTION_SEND, intent.action)
			assertEquals("text/plain", intent.type)
			assertEquals(expected, intent.getStringExtra(Intent.EXTRA_TEXT))
		}
	}
}
