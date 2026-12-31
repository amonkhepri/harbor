package org.briarproject.briar.android.connector

import android.content.Intent
import android.view.View
import android.widget.Button
import android.widget.TextView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.android.matrix.MatrixSetupActivity
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorRoomSuccessor
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.matrix.DisabledMatrixConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = LifecycleApplication::class)
class MatrixRoomSuccessorTest {
	private val connector = SuccessorConnector()
	private var held: MutableList<Runnable>? = null

	@Test
	fun noSuccessorShowsNoBanner() {
		assertEquals(View.GONE, bar(open().get()).visibility)
	}

	@Test
	fun joinedSuccessorOpensOnTap() {
		connector.next = successor(joined = true)
		val activity = open().get()
		assertEquals(View.VISIBLE, bar(activity).visibility)
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals("Open", action(activity).text.toString())
		tap(activity)
		val started = shadowOf(activity).nextStartedActivity
		assertEquals(
			ConnectorConversationActivity::class.java.name,
			started.component!!.className,
		)
		assertEquals(NEXT, started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
	}

	@Test
	fun unjoinedSuccessorGoesToTheConfirmedJoinAndARejectedJoinStaysOffered() {
		connector.next = successor(joined = false)
		val controller = open()
		val activity = controller.get()
		assertEquals("Join room", action(activity).text.toString())
		tap(activity)
		val started = shadowOf(activity).nextStartedActivity
		assertEquals(MatrixSetupActivity::class.java.name, started.component!!.className)
		assertEquals(NEXT, started.extras!!.keySet().map { started.getStringExtra(it) }.single())
		// The join was refused, so coming back changes nothing and nothing opens by itself.
		controller.pause().stop().start().resume()
		shadowOf(activity.mainLooper).idle()
		assertEquals("Join room", action(activity).text.toString())
		assertNull(shadowOf(activity).nextStartedActivity)
	}

	@Test
	fun unusableIdsGetNoAction() {
		val activity = open().get()
		for (id in listOf("", "!", "#alias:example.org", "!a b:example.org", "!a\u202E:x.org")) {
			connector.next = ConnectorRoomSuccessor.Successor(id, joined = true)
			reload(activity)
			assertEquals(id, View.VISIBLE, bar(activity).visibility)
			assertEquals(id, View.GONE, action(activity).visibility)
		}
		connector.next = ConnectorRoomSuccessor.Successor(ROOM, joined = true)
		reload(activity)
		assertEquals(View.GONE, bar(activity).visibility)
	}

	@Test
	fun idWithoutServerOpensWhenJoinedButCannotBeJoined() {
		connector.next = ConnectorRoomSuccessor.Successor("!opaque", joined = false)
		val activity = open().get()
		assertEquals(View.GONE, action(activity).visibility)
		connector.next = ConnectorRoomSuccessor.Successor("!opaque", joined = true)
		reload(activity)
		assertEquals(View.VISIBLE, action(activity).visibility)
	}

	@Test
	fun tapUsesAFreshRead() {
		connector.next = successor(joined = false)
		val activity = open().get()
		connector.next = successor(joined = true)
		tap(activity)
		val started = shadowOf(activity).nextStartedActivity
		assertEquals(NEXT, started.getStringExtra(ConnectorConversationActivity.THREAD_ID))
	}

	@Test
	fun rotationShowsTheBannerAgainWithoutOpening() {
		connector.next = successor(joined = true)
		val controller = open()
		controller.recreate()
		shadowOf(controller.get().mainLooper).idle()
		assertEquals(View.VISIBLE, bar(controller.get()).visibility)
		assertNull(shadowOf(controller.get()).nextStartedActivity)
	}

	@Test
	fun sessionLossHidesTheBannerAndBlocksTheTap() {
		connector.next = successor(joined = true)
		val activity = open().get()
		connector.current = false
		tap(activity)
		assertNull(shadowOf(activity).nextStartedActivity)
		assertEquals(View.GONE, bar(activity).visibility)
		connector.current = true
		reload(activity)
		connector.expired = true
		reload(activity)
		assertEquals(View.GONE, bar(activity).visibility)
	}

	@Test
	fun refreshDuringATapKeepsTheOpenButARoomSwitchCancelsIt() {
		connector.next = successor(joined = true)
		val activity = open().get()
		val queue = mutableListOf<Runnable>().also { held = it }
		tap(activity)
		activity.retryRefresh()
		queue.removeAt(1).run() // The reload lands first and starts a newer successor read.
		shadowOf(activity.mainLooper).idle()
		queue.removeAt(0).run()
		val started = shadowOf(activity).nextStartedActivity
		assertEquals(NEXT, started.getStringExtra(ConnectorConversationActivity.THREAD_ID))

		tap(activity)
		val read = queue.last()
		val other = ConnectorConversationActivity.intent(activity, ConnectorSources.MATRIX_ID, NEXT)
		// Away and back, so that only the cancellation can tell the tap is stale.
		val back = ConnectorConversationActivity.intent(activity, ConnectorSources.MATRIX_ID, ROOM)
		val onNewIntent = activity.javaClass.getDeclaredMethod("onNewIntent", Intent::class.java)
		onNewIntent.isAccessible = true
		onNewIntent.invoke(activity, other)
		onNewIntent.invoke(activity, back)
		read.run()
		assertNull(shadowOf(activity).nextStartedActivity)
	}

	private fun successor(joined: Boolean) = ConnectorRoomSuccessor.Successor(NEXT, joined)

	private fun bar(activity: ConnectorConversationActivity) =
		activity.findViewById<View>(R.id.connectorConversationSuccessorBar)

	private fun action(activity: ConnectorConversationActivity): Button {
		val text = activity.findViewById<TextView>(R.id.connectorConversationSuccessorText)
		assertEquals("This room was upgraded", text.text.toString().substringBefore('.'))
		return activity.findViewById(R.id.connectorConversationSuccessorAction)
	}

	private fun tap(activity: ConnectorConversationActivity) {
		action(activity).performClick()
		shadowOf(activity.mainLooper).idle()
	}

	private fun reload(activity: ConnectorConversationActivity) {
		activity.retryRefresh()
		shadowOf(activity.mainLooper).idle()
	}

	private fun open(): ActivityController<ConnectorConversationActivity> {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { r -> held?.add(r) ?: r.run() })
		val intent = ConnectorConversationActivity.intent(app, ConnectorSources.MATRIX_ID, ROOM)
		val controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		controller.get().setTheme(R.style.BriarTheme)
		controller.setup()
		shadowOf(controller.get().mainLooper).idle()
		return controller
	}

	private inner class SuccessorConnector :
		ReadOnlyConnector by DisabledMatrixConnector(),
		ConnectorRoomSuccessor {
		var next: ConnectorRoomSuccessor.Successor? = null
		var current = true
		var expired = false
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = !expired
		override fun isSessionExpired() = expired

		override fun getRecentMessageReadResult(threadId: String, limit: Int) = if (expired) {
			ConnectorMessageReadResult.SessionExpired
		} else {
			ConnectorMessageReadResult.Success(emptyList())
		}

		override fun prepareRoomSuccessor(threadId: String) =
			object : ConnectorRoomSuccessor.PreparedSuccessor {
				override fun isCurrent() = current
				override fun successor() = next
			}
	}

	private companion object {
		const val ROOM = "!room:example.org"
		const val NEXT = "!next:example.org"
	}
}
