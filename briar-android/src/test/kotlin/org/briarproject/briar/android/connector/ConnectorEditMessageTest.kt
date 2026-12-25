package org.briarproject.briar.android.connector

import android.app.Application
import android.content.DialogInterface
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.savedstate.SavedStateRegistryController
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorMessageEditor
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.verifyNoMoreInteractions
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class ConnectorEditMessageTest {
	@Test
	fun rejectedEditPreservesStateAndAllowsRetry() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorMessageEditor::class.java),
		) as ConnectorMessageEditor
		setField(activity, "connector", connector)
		val target = messageForConfirmation("a")
		val state = ConnectorConversationMessageListState(messages = listOf(target))
		setField(activity, "messageState", state)
		setField(activity, "olderRows", state.messages)
		activity.ioExecutor = Executor { throw RejectedExecutionException() }

		activity.confirmEditMessage("room", "a", "fixed")

		verifyNoInteractions(connector)
		assertEquals(state, getField<Any>(activity, "messageState"))
		assertEquals(state.messages, getField<Any>(activity, "olderRows"))

		`when`(connector.editTextMessage("room", "a", "fixed")).thenReturn(true)
		var retry: Runnable? = null
		activity.ioExecutor = Executor { retry = it }
		activity.confirmEditMessage("room", "a", "fixed")
		activity.finish()
		retry!!.run()
		verify(connector).editTextMessage("room", "a", "fixed")
	}

	@Test
	fun failedEditCanBeReopenedWithTheTypedTextAndSaved() {
		val (activity, editor, pending) = attachEditingActivity()
		`when`(editor.editTextMessage("room", "a", "fixed")).thenReturn(false, true)

		openEditDialog(activity).save("fixed")
		pending.removeAt(0).run()
		activity.tapEditAgain()

		val reopened = shownEditDialog(activity)!!
		assertEquals("typo", reopened.findViewById<TextView>(android.R.id.text1)!!.text.toString())
		assertEquals("fixed", reopened.findViewById<EditText>(android.R.id.edit)!!.text.toString())
		assertTrue(reopened.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled)
		reopened.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		ShadowLooper.idleMainLooper()
		pending.removeAt(0).run()
		ShadowLooper.idleMainLooper()

		verify(editor, times(2)).editTextMessage("room", "a", "fixed")
		val state = getField<ConnectorConversationMessageListState>(activity, "messageState")
		assertEquals("fixed", state.messages.single().text)
	}

	@Test
	fun editAgainIsIgnoredForAStaleRoomOrDestroyedActivity() {
		val (activity, _, pending) = attachEditingActivity()
		fun failEdit() {
			activity.confirmEditMessage("room", "a", "fixed")
			pending.removeAt(0).run()
			ShadowLooper.idleMainLooper()
		}

		failEdit()
		setField(activity, "threadId", "other")
		activity.tapEditAgain()
		assertNull(shownEditDialog(activity))

		setField(activity, "threadId", "room")
		failEdit()
		activity.finish()
		activity.tapEditAgain()
		assertNull(shownEditDialog(activity))
	}

	private fun attachEditingActivity(): Triple<
		ConnectorConversationActivity,
		ConnectorMessageEditor,
		MutableList<Runnable>,
		> {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		getField<SavedStateRegistryController>(activity, "mSavedStateRegistryController")
			.performRestore(null)
		getField<FragmentController>(activity, "mFragments").apply {
			attachHost(null)
			dispatchCreate()
			dispatchActivityCreated()
			dispatchStart()
			dispatchResume()
		}
		val list = BriarRecyclerView(activity)
		FrameLayout(activity).apply { id = android.R.id.content }.addView(list)
		val layoutManager = LinearLayoutManager(activity)
		list.setLayoutManager(layoutManager)
		list.setAdapter(getField<ConnectorConversationAdapter>(activity, "adapter"))
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorMessageEditor::class.java),
		)
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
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
		return Triple(activity, connector as ConnectorMessageEditor, pending)
	}

	private fun openEditDialog(activity: ConnectorConversationActivity): AlertDialog {
		ConnectorEditMessageDialogFragment.newInstance("room", "a", "typo")
			.show(activity.supportFragmentManager, ConnectorEditMessageDialogFragment.TAG)
		return shownEditDialog(activity)!!
	}

	private fun shownEditDialog(activity: ConnectorConversationActivity): AlertDialog? {
		activity.supportFragmentManager.executePendingTransactions()
		ShadowLooper.idleMainLooper()
		val fragment = activity.supportFragmentManager
			.findFragmentByTag(ConnectorEditMessageDialogFragment.TAG)
		return (fragment as DialogFragment?)?.dialog as AlertDialog?
	}

	private fun AlertDialog.save(text: String) {
		findViewById<EditText>(android.R.id.edit)!!.setText(text)
		getButton(DialogInterface.BUTTON_POSITIVE).performClick()
		ShadowLooper.idleMainLooper()
	}

	private fun ConnectorConversationActivity.tapEditAgain() {
		ShadowLooper.idleMainLooper()
		val action = getEditFailedSnackbar()!!.view
			.findViewById<Button>(com.google.android.material.R.id.snackbar_action)
		assertEquals(getString(R.string.connector_edit_again), action.text.toString())
		action.performClick()
	}

	@Test
	fun markMessageEditedReplacesOnlyTheConfirmedTextRow() {
		val target = messageForConfirmation("a")
		val echo = messageForConfirmation("a").copy(localEchoStatus = ConnectorLocalEchoStatus.SENT)
		val other = messageForConfirmation("b")
		val state = ConnectorConversationMessageListState(messages = listOf(target, echo, other))

		val updated = markMessageEdited(state, "room", "a", "fixed").messages

		assertEquals(target.copy(text = "fixed", isEdited = true), updated[0])
		assertEquals(echo, updated[1])
		assertEquals(other, updated[2])
	}

	@Test
	fun editDialogRestoresTargetAndOnlyNonBlankTextReachesTheEditor() {
		val args = ConnectorEditMessageDialogFragment.newInstance("room", "a", "typo").requireArguments()
		assertEquals("typo", args.getString("text"))
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		val connector = mock(
			ReadOnlyConnector::class.java,
			withSettings().extraInterfaces(ConnectorMessageEditor::class.java),
		)
		ConnectorConversationActivity::class.java.getDeclaredField("connector").apply {
			isAccessible = true
			set(activity, connector)
		}
		val pending = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { pending.add(it) }

		activity.confirmEditMessage("room", "a", " ")
		activity.confirmEditMessage(args.getString("threadId")!!, args.getString("messageId")!!, "fixed")
		activity.finish()
		pending.forEach { it.run() }

		val editor = connector as ConnectorMessageEditor
		verify(editor).editTextMessage("room", "a", "fixed")
		verifyNoMoreInteractions(editor)
	}
}

internal fun messageForConfirmation(id: String) = ConnectorConversationMessageItem(
	connectorSource = ConnectorSources.MATRIX,
	connectorThreadId = "room",
	connectorMessageId = id,
	dateMillis = 1L,
	isOutgoing = true,
	text = "typo",
	type = ConnectorMessageType.TEXT,
)
