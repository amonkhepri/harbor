package org.briarproject.briar.android.connector

import android.app.Application
import android.os.Parcel
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.fragment.app.FragmentFactory
import androidx.recyclerview.widget.LinearLayoutManager
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessageDeleter
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.mockito.Mockito.withSettings
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorDeleteConfirmationTest {
	@Test
	fun rejectedDeletePreservesStateAndAllowsRetry() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorMessageDeleter::class.java),
		) as ConnectorMessageDeleter
		setField(activity, "connector", connector)
		val target = messageForConfirmation("a").copy(type = ConnectorMessageType.FILE)
		val state = ConnectorConversationMessageListState(messages = listOf(target))
		setField(activity, "messageState", state)
		setField(activity, "olderRows", state.messages)
		val downloads = getField<MutableMap<String, AtomicBoolean>>(activity, "activeDownloads")
		val cancelled = AtomicBoolean()
		downloads[target.stableId] = cancelled
		activity.ioExecutor = Executor { throw RejectedExecutionException() }

		activity.confirmDeleteMessage("room", "a")

		verifyNoInteractions(connector)
		assertEquals(state, getField<Any>(activity, "messageState"))
		assertEquals(state.messages, getField<Any>(activity, "olderRows"))
		assertSame(cancelled, downloads[target.stableId])
		assertFalse(cancelled.get())

		`when`(connector.deleteMessage("room", "a")).thenReturn(true)
		var retry: Runnable? = null
		activity.ioExecutor = Executor { retry = it }
		activity.confirmDeleteMessage("room", "a")
		activity.finish()
		retry!!.run()
		verify(connector).deleteMessage("room", "a")
	}

	@Test
	fun failedDeleteCanBeRetriedOnceFromTheSnackbar() {
		val (activity, deleter, pending) = attachDeletingActivity()
		`when`(deleter.deleteMessage("room", "a")).thenReturn(false, true)

		activity.confirmDeleteMessage("room", "a")
		pending.removeAt(0).run()
		ShadowLooper.idleMainLooper()
		val action = activity.retryAction()
		action.performClick()
		action.performClick()
		assertEquals(1, pending.size)
		pending.removeAt(0).run()
		ShadowLooper.idleMainLooper()

		verify(deleter, times(2)).deleteMessage("room", "a")
		val state = getField<ConnectorConversationMessageListState>(activity, "messageState")
		assertEquals(ConnectorMessageType.DELETED, state.messages.single().type)
	}

	@Test
	fun retryIsIgnoredAfterRoomLeaveSessionLossOrDestroy() {
		val (activity, deleter, pending) = attachDeletingActivity()
		val connector = deleter as ReadOnlyConnector
		fun failThenTapRetry(makeStale: () -> Unit) {
			activity.confirmDeleteMessage("room", "a")
			pending.removeAt(0).run()
			ShadowLooper.idleMainLooper()
			val action = activity.retryAction()
			makeStale()
			action.performClick()
			assertTrue(pending.isEmpty())
		}

		failThenTapRetry { setField(activity, "threadId", "other") }
		setField(activity, "threadId", "room")
		failThenTapRetry { `when`(connector.isSessionExpired()).thenReturn(true) }
		`when`(connector.isSessionExpired()).thenReturn(false)
		failThenTapRetry { activity.finish() }

		verify(deleter, times(3)).deleteMessage("room", "a")
	}

	private fun ConnectorConversationActivity.retryAction(): Button {
		val action = getDeleteFailedSnackbar()!!.view
			.findViewById<Button>(com.google.android.material.R.id.snackbar_action)
		assertEquals(
			getString(R.string.connector_conversation_retry_refresh),
			action.text.toString(),
		)
		return action
	}

	private fun attachDeletingActivity(): Triple<
		ConnectorConversationActivity,
		ConnectorMessageDeleter,
		MutableList<Runnable>,
		> {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val list = BriarRecyclerView(activity)
		FrameLayout(activity).apply { id = android.R.id.content }.addView(list)
		val layoutManager = LinearLayoutManager(activity)
		list.setLayoutManager(layoutManager)
		list.setAdapter(getField<ConnectorConversationAdapter>(activity, "adapter"))
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorMessageDeleter::class.java),
		)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
		mapOf(
			"list" to list,
			"layoutManager" to layoutManager,
			"composeBar" to FrameLayout(activity),
			"composeText" to ConnectorComposeText(activity),
			"sendButton" to Button(activity),
			"attachButton" to ImageButton(activity),
			"fileButton" to ImageButton(activity),
			"findBar" to FrameLayout(activity),
			"findQuery" to EditText(activity),
			"findCount" to TextView(activity),
			"findPrevious" to ImageButton(activity),
			"findNext" to ImageButton(activity),
			"connector" to connector,
			"sourceName" to ConnectorSources.MATRIX.displayName,
			"threadId" to "room",
			"messageState" to ConnectorConversationMessageListState(
				messages = listOf(messageForConfirmation("a")),
			),
		).forEach { (name, value) -> setField(activity, name, value) }
		val pending = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { pending.add(it) }
		return Triple(activity, connector as ConnectorMessageDeleter, pending)
	}

	@Test
	fun restoredTargetDeletesBeforeMessagesReload() {
		val original = ConnectorDeleteMessageDialogFragment.newInstance("room", "message")
		val parcel = Parcel.obtain()
		val restoredArguments = try {
			parcel.writeBundle(original.requireArguments())
			parcel.setDataPosition(0)
			parcel.readBundle(javaClass.classLoader)!!
		} finally {
			parcel.recycle()
		}
		val restored = FragmentFactory().instantiate(
			javaClass.classLoader,
			ConnectorDeleteMessageDialogFragment::class.java.name,
		) as ConnectorDeleteMessageDialogFragment
		restored.arguments = restoredArguments
		assertEquals("room", restored.requireArguments().getString("threadId"))
		assertEquals("message", restored.requireArguments().getString("messageId"))

		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorMessageDeleter::class.java),
		)
		ConnectorConversationActivity::class.java.getDeclaredField("connector").apply {
			isAccessible = true
			set(activity, connector)
		}
		var pending: Runnable? = null
		activity.ioExecutor = Executor { pending = it }
		activity.confirmDeleteMessage(
			restored.requireArguments().getString("threadId")!!,
			restored.requireArguments().getString("messageId")!!,
		)
		// The recreated activity still has empty messageState. Finishing skips UI feedback only.
		activity.finish()
		pending!!.run()
		verify(connector as ConnectorMessageDeleter).deleteMessage("room", "message")
	}
}
