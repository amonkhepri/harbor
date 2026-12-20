package org.briarproject.briar.android.connector

import android.app.Application
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorReactionRemover
import org.briarproject.briar.api.connector.ConnectorReactionSender
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.doReturn
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoMoreInteractions
import org.mockito.Mockito.withSettings
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorReactionTest {

	@Test
	fun reactionDialogPassesArgumentsAndProvidesChoices() {
		val args = ConnectorReactionDialogFragment.newInstance("room", "a").requireArguments()
		assertEquals("room", args.getString("threadId"))
		assertEquals("a", args.getString("messageId"))
		assertEquals(6, ConnectorReactionDialogFragment.DEFAULT_REACTIONS.size)
		assertEquals("👍", ConnectorReactionDialogFragment.DEFAULT_REACTIONS[0])
	}

	@Test
	fun confirmReactionDelegatesToSenderAndProtectsAgainstDuplicateSubmissions() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorReactionSender::class.java),
		)
		ConnectorConversationActivity::class.java.getDeclaredField("reactionSender").apply {
			isAccessible = true
			set(activity, connector)
		}
		val pending = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { pending.add(it) }

		// Blank reaction is ignored
		activity.confirmReaction("room", "a", " ")
		activity.confirmReaction("room", "", "👍")

		// First valid reaction schedules execution
		activity.confirmReaction("room", "a", "👍")
		assertEquals(1, pending.size)

		// Duplicate in-flight submission for same (room, message, reaction) is blocked
		activity.confirmReaction("room", "a", "👍")
		assertEquals(1, pending.size)

		// Different reaction on same message can proceed
		activity.confirmReaction("room", "a", "❤️")
		assertEquals(2, pending.size)

		activity.finish()
		pending.forEach { it.run() }

		val sender = connector as ConnectorReactionSender
		verify(sender).sendReaction("room", "a", "👍")
		verify(sender).sendReaction("room", "a", "❤️")
		verifyNoMoreInteractions(sender)
	}

	@Test
	fun reactionDialogIncludesOwnReactionsAndAppendsCustomReactions() {
		val dialog = ConnectorReactionDialogFragment.newInstance(
			"room",
			"a",
			arrayListOf("👍", "🚀"),
		)
		val args = dialog.requireArguments()
		assertEquals(arrayListOf("👍", "🚀"), args.getStringArrayList("ownReactions"))
	}

	@Test
	fun confirmReactionWithRemoveDelegatesToRemoverAndProtectsAgainstDuplicateSubmissions() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(
				ConnectorReactionSender::class.java,
				ConnectorReactionRemover::class.java,
			),
		)
		ConnectorConversationActivity::class.java.getDeclaredField("reactionSender").apply {
			isAccessible = true
			set(activity, connector)
		}
		ConnectorConversationActivity::class.java.getDeclaredField("reactionRemover").apply {
			isAccessible = true
			set(activity, connector)
		}
		val pending = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { pending.add(it) }

		// Blank reaction is ignored
		activity.confirmReaction("room", "a", " ", isRemove = true)
		activity.confirmReaction("room", "", "👍", isRemove = true)

		// First valid removal schedules execution
		activity.confirmReaction("room", "a", "👍", isRemove = true)
		assertEquals(1, pending.size)

		// Duplicate in-flight removal for same (room, message, reaction) is blocked
		activity.confirmReaction("room", "a", "👍", isRemove = true)
		assertEquals(1, pending.size)

		activity.finish()
		pending.forEach { it.run() }

		val remover = connector as ConnectorReactionRemover
		verify(remover).removeReaction("room", "a", "👍")
		verifyNoMoreInteractions(remover)
	}

	@Test
	fun rejectedReactionSendCanBeRetried() {
		assertReactionRetry(isRemove = false)
	}

	@Test
	fun rejectedReactionRemovalCanBeRetried() {
		assertReactionRetry(isRemove = true)
	}

	private fun assertReactionRetry(isRemove: Boolean) {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val sender = mock(ConnectorReactionSender::class.java)
		val remover = mock(ConnectorReactionRemover::class.java)
		activity.javaClass.getDeclaredField("reactionSender").apply {
			isAccessible = true
			set(activity, sender)
		}
		activity.javaClass.getDeclaredField("reactionRemover").apply {
			isAccessible = true
			set(activity, remover)
		}
		var submissions = 0
		activity.ioExecutor = Executor {
			submissions++
			throw RejectedExecutionException()
		}
		activity.confirmReaction("room", "a", "👍", isRemove)
		assertEquals(1, submissions)
		verifyNoMoreInteractions(sender, remover)

		doReturn(true).`when`(sender).sendReaction("room", "a", "👍")
		doReturn(true).`when`(remover).removeReaction("room", "a", "👍")
		activity.ioExecutor = Executor { it.run() }
		activity.confirmReaction("room", "a", "👍", isRemove)
		if (isRemove) {
			verify(remover).removeReaction("room", "a", "👍")
		} else {
			verify(sender).sendReaction("room", "a", "👍")
		}
		verifyNoMoreInteractions(sender, remover)
	}
}
