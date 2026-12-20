package org.briarproject.briar.android.connector

import android.app.Application
import android.content.ContentProvider
import android.net.Uri
import android.view.LayoutInflater
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorLocalEchoStatus.FAILED
import org.briarproject.briar.android.connector.ConnectorLocalEchoStatus.PENDING
import org.briarproject.briar.android.connector.ConnectorLocalEchoStatus.SENT
import org.briarproject.briar.android.view.BriarRecyclerView
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorImageSender
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorReplySender
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorLocalEchoTest {
	private val server = ConnectorConversationMessageItem(
		ConnectorSources.MATRIX,
		"room",
		"event",
		2_000,
		true,
		"hello",
		ConnectorMessageType.TEXT,
	)

	private class MediaConnector :
		ReadOnlyConnector,
		ConnectorImageSender,
		ConnectorFileSender {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())
		var imageSendCount = 0
		override fun sendImage(
			threadId: String,
			imageBytes: ByteArray,
			fileName: String,
			mimeType: String,
		) = true.also { imageSendCount++ }
		override fun prepareFileSend(threadId: String) =
			ConnectorFileSender.PreparedFileSend { _, _, _ -> true }
	}

	private fun buildActivityForMediaSend(
		connector: ReadOnlyConnector,
		work: MutableList<Runnable>,
	): ConnectorConversationActivity {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val root = FrameLayout(activity).apply { id = android.R.id.content }
		val list = BriarRecyclerView(activity)
		root.addView(list)
		val manager = LinearLayoutManager(activity)
		list.setLayoutManager(manager)
		val adapter = ConnectorConversationActivity::class.java.getDeclaredField("adapter").apply {
			isAccessible = true
		}.get(activity) as ConnectorConversationAdapter
		list.setAdapter(adapter)
		setField(activity, "list", list)
		setField(activity, "layoutManager", manager)
		setField(activity, "composeText", EditText(activity))
		setField(activity, "composeBar", root)
		setField(activity, "sendButton", Button(activity))
		setField(activity, "attachButton", ImageButton(activity))
		setField(activity, "fileButton", ImageButton(activity))
		setField(activity, "findBar", FrameLayout(activity))
		setField(activity, "findQuery", EditText(activity))
		setField(activity, "findCount", TextView(activity))
		setField(activity, "findPrevious", ImageButton(activity))
		setField(activity, "findNext", ImageButton(activity))
		setField(activity, "connector", connector)
		setField(activity, "threadId", "room")
		activity.ioExecutor = Executor { work.add(it) }
		return activity
	}

	private class FakeTextConnector(
		var enabled: Boolean = true,
		var authorized: Boolean = true,
		var sendResult: Boolean = true,
	) : ReadOnlyConnector,
		ConnectorTextSender {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = enabled
		override fun isAuthorized() = authorized
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())
		var sendCount = 0
		override fun sendText(threadId: String, text: String) = sendResult.also { sendCount++ }
	}

	private fun buildActivityForTextSend(
		connector: ReadOnlyConnector,
		work: MutableList<Runnable>,
	): ConnectorConversationActivity = buildActivityForMediaSend(connector, work).also {
		setField(it, "textSender", connector as? ConnectorTextSender)
	}

	private fun sendFailingText(
		activity: ConnectorConversationActivity,
		work: MutableList<Runnable>,
		text: String = "retry",
	): ConnectorConversationMessageItem {
		(getField(activity, "composeText") as EditText).setText(text)
		val send = ConnectorConversationActivity::class.java.getDeclaredMethod("onSendClicked")
		send.apply { isAccessible = true }.invoke(activity)
		work.removeAt(0).run()
		return messageState(activity).messages.last()
	}

	private fun echoStatus(activity: ConnectorConversationActivity): ConnectorLocalEchoStatus? =
		messageState(activity).messages.single().localEchoStatus

	private fun setField(activity: ConnectorConversationActivity, name: String, value: Any?) {
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply {
			isAccessible = true
		}.set(activity, value)
	}

	private fun getField(activity: ConnectorConversationActivity, name: String): Any? =
		ConnectorConversationActivity::class.java.getDeclaredField(name).apply {
			isAccessible = true
		}.get(activity)

	private fun invokeUriMethod(activity: ConnectorConversationActivity, method: String, uri: Uri?) {
		ConnectorConversationActivity::class.java.getDeclaredMethod(method, Uri::class.java).apply {
			isAccessible = true
		}.invoke(activity, uri)
	}

	private fun invokeCompleteEcho(
		activity: ConnectorConversationActivity,
		method: String,
		sent: Boolean,
	) {
		ConnectorConversationActivity::class.java
			.getDeclaredMethod(method, Boolean::class.javaPrimitiveType)
			.apply { isAccessible = true }
			.invoke(activity, sent)
	}

	private fun messageState(
		activity: ConnectorConversationActivity,
	): ConnectorConversationMessageListState = getField(activity, "messageState")
		as ConnectorConversationMessageListState

	@Test fun activityFailureRetainsComposeTextAndMarksPendingRowFailed() {
		Localizer.initialize(RuntimeEnvironment.getApplication().getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val root = FrameLayout(activity).apply { id = android.R.id.content }
		val list = BriarRecyclerView(activity)
		root.addView(list)
		val compose = EditText(activity).apply { setText("  hello  ") }
		val connector = object : ReadOnlyConnector, ConnectorTextSender {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(emptyList())
			override fun sendText(threadId: String, text: String): Boolean {
				assertEquals("room", threadId)
				assertEquals("hello", text)
				return false
			}
		}
		fun set(name: String, value: Any) {
			ConnectorConversationActivity::class.java.getDeclaredField(name).apply {
				isAccessible = true
			}.set(activity, value)
		}
		val manager = LinearLayoutManager(activity)
		list.setLayoutManager(manager)
		val adapter = ConnectorConversationActivity::class.java.getDeclaredField("adapter").apply {
			isAccessible = true
		}.get(activity) as ConnectorConversationAdapter
		list.setAdapter(adapter)
		set("list", list)
		set("layoutManager", manager)
		set("composeText", compose)
		set("composeBar", root)
		set("sendButton", Button(activity))
		set("attachButton", ImageButton(activity))
		set("fileButton", ImageButton(activity))
		set("findBar", FrameLayout(activity))
		set("findQuery", EditText(activity))
		set("findCount", TextView(activity))
		set("findPrevious", ImageButton(activity))
		set("findNext", ImageButton(activity))
		set("connector", connector)
		set("textSender", connector)
		set("threadId", "room")
		val work = mutableListOf<Runnable>()
		activity.ioExecutor = Executor { work.add(it) }
		ConnectorConversationActivity::class.java.getDeclaredMethod("onSendClicked").apply {
			isAccessible = true
		}.invoke(activity)
		fun state() = ConnectorConversationActivity::class.java.getDeclaredField("messageState")
			.apply { isAccessible = true }.get(activity) as ConnectorConversationMessageListState
		assertEquals(ConnectorLocalEchoStatus.PENDING, state().messages.single().localEchoStatus)
		assertEquals(false, compose.isEnabled)
		work.single().run()
		assertEquals(ConnectorLocalEchoStatus.FAILED, state().messages.single().localEchoStatus)
		assertEquals("  hello  ", compose.text.toString())
		assertTrue(compose.isEnabled)
	}

	@Test fun pendingRowAppendsAndReconcilesOnlyAfterSendCompletes() {
		val old = server.copy(connectorMessageId = "old")
		var state = ConnectorConversationMessageListState(messages = listOf(old))
			.beginTextSend(ConnectorSources.MATRIX, "room", "hello", 2_000)
		val echo = state.messages.last()
		assertEquals(old, state.messages.first())
		assertEquals(ConnectorLocalEchoStatus.PENDING, echo.localEchoStatus)
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(view)
		holder.bind(echo)
		assertEquals("hello", view.findViewById<TextView>(R.id.connectorMessageText).text.toString())
		assertEquals(
			"Sending…",
			view.findViewById<TextView>(R.id.connectorMessageDirection).text.toString(),
		)
		state = state.reconcile(listOf(old, server))
		assertEquals(3, state.messages.size)
		state = state.completeSend(echo.stableId, true).reconcile(listOf(old))
		val sentEcho = echo.copy(localEchoStatus = ConnectorLocalEchoStatus.SENT)
		assertEquals(sentEcho, state.messages.last())
		state = state.reconcile(listOf(old, server))
		assertEquals(listOf(old, server), state.messages)
		assertTrue(state.localEchoes.isEmpty())
		holder.bind(state.messages.last())
		assertEquals(
			view.resources.getString(R.string.connector_conversation_direction_outgoing),
			view.findViewById<TextView>(R.id.connectorMessageDirection).text.toString(),
		)
	}

	@Test fun failureKeepsTextAndIdentityThroughEmptyAndFailedReloads() {
		var state = ConnectorConversationMessageListState()
			.beginTextSend(ConnectorSources.MATRIX, "room", "hello", 2_000)
		val id = state.messages.single().stableId
		state = state.completeSend(id, false).reconcile(emptyList())
		state = ConnectorConversationMessageListState().withAvailabilityState(
			ConnectorConversationAvailabilityState.LOAD_FAILED,
			state,
			"load failed",
		)
		val failed = state.messages.single()
		assertEquals(id, failed.stableId)
		assertEquals("hello", failed.text)
		assertEquals(ConnectorLocalEchoStatus.FAILED, failed.localEchoStatus)
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		ConnectorConversationAdapter.MessageViewHolder(view).bind(failed)
		assertEquals(
			"Message could not be sent",
			view.findViewById<TextView>(R.id.connectorMessageDirection).text.toString(),
		)
		assertTrue(ConnectorConversationMessageListState().localEchoes.isEmpty())
	}

	@Test fun unrelatedOrHistoricalRowsDoNotConsumeEcho() {
		var state = ConnectorConversationMessageListState()
			.beginTextSend(ConnectorSources.MATRIX, "room", "hello", 2_000)
		state = state.completeSend(state.messages.last().stableId, true)
		for (unrelated in listOf(
			server.copy(isOutgoing = false),
			server.copy(connectorThreadId = "other"),
			server.copy(dateMillis = 1_000),
			server.copy(connectorSource = ConnectorSources.TELEGRAM),
			server.copy(text = "other"),
		)) {
			assertEquals(1, state.reconcile(listOf(unrelated)).localEchoes.size)
		}
	}

	@Test fun successfulResendDoesNotConsumeTheEarlierFailedRow() {
		var state = ConnectorConversationMessageListState()
			.beginTextSend(ConnectorSources.MATRIX, "room", "hello", 2_000)
		val failedId = state.messages.last().stableId
		state = state.completeSend(failedId, false)
			.beginTextSend(ConnectorSources.MATRIX, "room", "hello", 2_000)
		state = state.completeSend(state.messages.last().stableId, true)
			.reconcile(listOf(server))
		assertEquals(listOf(server), state.messages.filter { it.localEchoStatus == null })
		assertEquals(failedId, state.localEchoes.single().item.stableId)
		assertEquals(ConnectorLocalEchoStatus.FAILED, state.messages.last().localEchoStatus)
	}

	@Test fun oneServerMessageCannotConsumeTwoIdenticalSendsAcrossReloads() {
		var state = ConnectorConversationMessageListState()
		repeat(2) {
			state = state.beginTextSend(ConnectorSources.MATRIX, "room", "hello", 2_000)
			state = state.completeSend(state.messages.last().stableId, true)
		}
		state = state.reconcile(listOf(server)).reconcile(listOf(server))
		assertEquals(1, state.localEchoes.size)
		assertEquals(2, state.messages.size)
		state = state.reconcile(listOf(server, server.copy(connectorMessageId = "second")))
		assertTrue(state.localEchoes.isEmpty())
	}

	@Test fun imageSendAddsPendingPhotoRowThenReconcilesOnSuccess() {
		val connector = MediaConnector()
		val work = mutableListOf<Runnable>()
		val activity = buildActivityForMediaSend(connector, work)
		setField(activity, "imageSender", connector)
		setField(activity, "imageUpload", ConnectorImageUploadState())

		invokeUriMethod(activity, "onImageChosen", Uri.parse("content://picker/image/1"))

		val pending = messageState(activity).messages.last()
		assertEquals(ConnectorMessageType.PHOTO, pending.type)
		assertEquals(ConnectorLocalEchoStatus.PENDING, pending.localEchoStatus)
		assertEquals(pending.stableId, getField(activity, "pendingImageEchoId"))
		assertTrue("send should be queued, not yet run", work.isNotEmpty())
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		ConnectorConversationAdapter.MessageViewHolder(view).bind(pending)
		assertEquals(
			view.resources.getString(R.string.connector_message_photo),
			view.findViewById<TextView>(R.id.connectorMessageText).text.toString(),
		)

		invokeCompleteEcho(activity, "completeImageEcho", true)

		assertNull(getField(activity, "pendingImageEchoId"))
		val server = pending.copy(connectorMessageId = "server", localEchoStatus = null)
		assertEquals(listOf(server), messageState(activity).reconcile(listOf(server)).messages)
	}

	@Test fun rejectedImageSendFailsPhotoEchoAndAllowsRetry() {
		val connector = MediaConnector()
		val work = mutableListOf<Runnable>()
		val activity = buildActivityForMediaSend(connector, work)
		val upload = ConnectorImageUploadState()
		setField(activity, "imageSender", connector)
		setField(activity, "imageUpload", upload)
		val uri = Uri.parse("content://picker/image/3")
		val provider = Mockito.mock(ContentProvider::class.java)
		Mockito.`when`(provider.getType(uri)).thenReturn("image/png")
		ShadowContentResolver.registerProviderInternal("picker", provider)
		shadowOf(activity.contentResolver).registerInputStream(uri, byteArrayOf(1).inputStream())
		val executor = activity.ioExecutor
		activity.ioExecutor = Executor { throw RejectedExecutionException() }

		invokeUriMethod(activity, "onImageChosen", uri)

		assertEquals(0, connector.imageSendCount)
		assertEquals(ConnectorImageUploadState.Status.FAILED, upload.status.value)
		assertEquals(uri.toString(), upload.pendingImage)

		// The fixture skips onCreate. Deliver the retained result to its completion handlers.
		val completed = activity.javaClass.getDeclaredMethod(
			"onSendCompleted",
			Boolean::class.javaPrimitiveType,
			Boolean::class.javaPrimitiveType,
		).apply { isAccessible = true }
		upload.status.observeForever { status ->
			val sent = when (status) {
				ConnectorImageUploadState.Status.FAILED -> false
				ConnectorImageUploadState.Status.SENT -> true
				else -> return@observeForever
			}
			invokeCompleteEcho(activity, "completeImageEcho", sent)
			completed.invoke(activity, sent, false)
			upload.acknowledge()
		}
		assertEquals(false, getField(activity, "sendInFlight"))
		assertTrue((getField(activity, "composeText") as EditText).isEnabled)
		assertNull(getField(activity, "pendingImageEchoId"))
		assertEquals(ConnectorMessageType.PHOTO, messageState(activity).messages.single().type)
		assertEquals(FAILED, echoStatus(activity))

		activity.ioExecutor = executor
		invokeUriMethod(activity, "onImageChosen", Uri.parse(upload.pendingImage!!))
		work.removeAt(0).run()

		assertEquals(1, connector.imageSendCount)
		assertNull(upload.pendingImage)
		assertEquals(SENT, messageState(activity).messages.last().localEchoStatus)
	}

	@Test fun imageSendFailureMarksPendingRowFailedAndKeepsRecoverableSelection() {
		val connector = MediaConnector()
		val work = mutableListOf<Runnable>()
		val activity = buildActivityForMediaSend(connector, work)
		setField(activity, "imageSender", connector)
		val imageUpload = ConnectorImageUploadState()
		setField(activity, "imageUpload", imageUpload)
		val uri = Uri.parse("content://picker/image/2")

		invokeUriMethod(activity, "onImageChosen", uri)
		imageUpload.complete(false)
		invokeCompleteEcho(activity, "completeImageEcho", false)

		assertEquals(
			ConnectorLocalEchoStatus.FAILED,
			messageState(activity).messages.last().localEchoStatus,
		)
		assertEquals(uri.toString(), imageUpload.pendingImage)
	}

	@Test fun fileSendAddsPendingFileRowThenReconcilesOnSuccess() {
		val connector = MediaConnector()
		val work = mutableListOf<Runnable>()
		val activity = buildActivityForMediaSend(connector, work)
		setField(activity, "fileSender", connector)
		val fileUpload = ConnectorFileUploadState()
		fileUpload.pick(connector.prepareFileSend("room")!!)
		setField(activity, "fileUpload", fileUpload)

		invokeUriMethod(activity, "onFileChosen", Uri.parse("content://provider/document/1"))

		val pending = messageState(activity).messages.last()
		assertEquals(ConnectorMessageType.FILE, pending.type)
		assertEquals(ConnectorLocalEchoStatus.PENDING, pending.localEchoStatus)
		assertEquals(pending.stableId, getField(activity, "pendingFileEchoId"))
		assertTrue("send should be queued, not yet run", work.isNotEmpty())
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		ConnectorConversationAdapter.MessageViewHolder(view).bind(pending)
		assertEquals(
			view.resources.getString(R.string.connector_message_file),
			view.findViewById<TextView>(R.id.connectorMessageText).text.toString(),
		)

		invokeCompleteEcho(activity, "completeFileEcho", true)

		assertNull(getField(activity, "pendingFileEchoId"))
		val server = pending.copy(connectorMessageId = "server", localEchoStatus = null)
		assertEquals(listOf(server), messageState(activity).reconcile(listOf(server)).messages)
	}

	@Test fun fileSendFailureMarksPendingRowFailedInPlace() {
		val connector = MediaConnector()
		val work = mutableListOf<Runnable>()
		val activity = buildActivityForMediaSend(connector, work)
		setField(activity, "fileSender", connector)
		val fileUpload = ConnectorFileUploadState()
		fileUpload.pick(connector.prepareFileSend("room")!!)
		setField(activity, "fileUpload", fileUpload)

		invokeUriMethod(activity, "onFileChosen", Uri.parse("content://provider/document/2"))
		invokeCompleteEcho(activity, "completeFileEcho", false)

		val failed = messageState(activity).messages.last()
		assertEquals(ConnectorMessageType.FILE, failed.type)
		assertEquals(ConnectorLocalEchoStatus.FAILED, failed.localEchoStatus)
	}

	@Test fun completingMediaEchoWithoutAPendingSendIsANoOpAcrossActivityRecreation() {
		val connector = MediaConnector()
		val work = mutableListOf<Runnable>()
		val activity = buildActivityForMediaSend(connector, work)
		setField(activity, "imageSender", connector)
		setField(activity, "fileSender", connector)

		invokeCompleteEcho(activity, "completeImageEcho", true)
		invokeCompleteEcho(activity, "completeFileEcho", false)

		assertTrue(messageState(activity).messages.isEmpty())
	}

	@Test fun testRetryStateTransitionFailedToPendingToSentOnSuccess() {
		val work = mutableListOf<Runnable>()
		val connector = FakeTextConnector(sendResult = false)
		val activity = buildActivityForTextSend(connector, work)
		val failedItem = sendFailingText(activity, work, "retry me")
		assertEquals(FAILED, failedItem.localEchoStatus)

		connector.sendResult = true
		activity.onRetrySendClicked(failedItem)
		val pendingStatus = messageState(activity).messages.single().localEchoStatus
		assertEquals(PENDING, pendingStatus)
		assertEquals(1, work.size)

		work.removeAt(0).run()
		val sentStatus = messageState(activity).messages.single().localEchoStatus
		assertEquals(SENT, sentStatus)
	}

	@Test fun testRetryStateTransitionFailedToPendingToFailedOnFailure() {
		val work = mutableListOf<Runnable>()
		val connector = FakeTextConnector(sendResult = false)
		val activity = buildActivityForTextSend(connector, work)
		val failedItem = sendFailingText(activity, work, "retry fail")
		assertEquals(FAILED, failedItem.localEchoStatus)

		activity.onRetrySendClicked(failedItem)
		val pendingStatus = messageState(activity).messages.single().localEchoStatus
		assertEquals(PENDING, pendingStatus)
		work.removeAt(0).run()
		val failedStatus = messageState(activity).messages.single().localEchoStatus
		assertEquals(FAILED, failedStatus)
	}

	@Test fun testAdapterClickFiresRetryOnlyForFailedEchoes() {
		val work = mutableListOf<Runnable>()
		val connector = FakeTextConnector(sendResult = true)
		val activity = buildActivityForTextSend(connector, work)
		val view = LayoutInflater.from(activity).inflate(R.layout.list_item_connector_message, null)
		val holder = ConnectorConversationAdapter.MessageViewHolder(
			view,
			null,
			activity::onRetrySendClicked,
		)

		val nonFailed = listOf(
			server.copy(isOutgoing = false),
			server,
			server.copy(localEchoStatus = PENDING),
			server.copy(localEchoStatus = SENT),
		)
		nonFailed.forEach {
			holder.bind(it)
			assertFalse(view.performClick())
		}
		assertEquals(0, connector.sendCount)

		val failed = server.copy(localEchoStatus = FAILED)
		setField(
			activity,
			"messageState",
			ConnectorConversationMessageListState(
				listOf(failed),
				localEchoes = listOf(ConnectorLocalEcho(failed, emptySet(), true)),
			),
		)
		holder.bind(failed)
		assertTrue(view.performClick())
		assertEquals(1, work.size)
		val pendingStatus = messageState(activity).messages.single().localEchoStatus
		assertEquals(PENDING, pendingStatus)
	}

	@Test fun testDuplicateClickSuppressedWhileRetryInFlight() {
		val work = mutableListOf<Runnable>()
		val connector = FakeTextConnector(sendResult = false)
		val activity = buildActivityForTextSend(connector, work)
		val failedItem = sendFailingText(activity, work, "dup click")
		assertEquals(FAILED, failedItem.localEchoStatus)

		activity.onRetrySendClicked(failedItem)
		assertEquals(1, work.size)
		val pendingStatus = messageState(activity).messages.single().localEchoStatus
		assertEquals(PENDING, pendingStatus)

		activity.onRetrySendClicked(failedItem)
		assertEquals(1, work.size)

		connector.sendResult = true
		work.removeAt(0).run()
		val sentStatus = messageState(activity).messages.single().localEchoStatus
		assertEquals(SENT, sentStatus)
	}

	@Test fun testRetryFencedAgainstLogoutAndLifecycleCancellation() {
		val work = mutableListOf<Runnable>()
		val connector = FakeTextConnector(sendResult = false)
		val activity = buildActivityForTextSend(connector, work)
		val failedItem = sendFailingText(activity, work, "fenced")
		assertEquals(FAILED, failedItem.localEchoStatus)

		// Suppressed when logged out
		connector.authorized = false
		activity.onRetrySendClicked(failedItem)
		assertTrue(work.isEmpty())
		val loggedOutStatus = messageState(activity).messages.single().localEchoStatus
		assertEquals(FAILED, loggedOutStatus)

		// Mid-flight logout: background failure reverts to FAILED without getting stuck at PENDING
		connector.authorized = true
		activity.onRetrySendClicked(failedItem)
		assertEquals(1, work.size)
		assertEquals(PENDING, messageState(activity).messages.single().localEchoStatus)
		connector.authorized = false
		work.removeAt(0).run()
		assertEquals(FAILED, messageState(activity).messages.single().localEchoStatus)

		// In-flight retry cancelled when finishing/destroyed does not crash or update view
		connector.authorized = true
		connector.sendResult = true
		activity.onRetrySendClicked(failedItem)
		assertEquals(1, work.size)
		val inFlightStatus = messageState(activity).messages.single().localEchoStatus
		assertEquals(PENDING, inFlightStatus)

		activity.finish()
		assertTrue(activity.isFinishing)
		(getField(activity, "retryOwner") as ConnectorConversationRetryOwner).invalidate()

		// New retry ignored when finishing
		activity.onRetrySendClicked(failedItem)
		assertEquals(1, work.size)

		// Queued background result does not mutate state after destruction
		work.removeAt(0).run()
		val cancelledStatus = messageState(activity).messages.single().localEchoStatus
		assertEquals(PENDING, cancelledStatus)
	}

	@Test fun testConcurrentRetriesForDifferentMessagesDoNotInvalidateEachOther() {
		val work = mutableListOf<Runnable>()
		val connector = FakeTextConnector(sendResult = false)
		val activity = buildActivityForTextSend(connector, work)
		val failed1 = sendFailingText(activity, work, "first fail")
		val failed2 = sendFailingText(activity, work, "second fail")
		assertEquals(FAILED, failed1.localEchoStatus)
		assertEquals(FAILED, failed2.localEchoStatus)

		activity.onRetrySendClicked(failed1)
		activity.onRetrySendClicked(failed2)
		assertEquals(2, work.size)
		val pending = messageState(activity).messages
		assertEquals(PENDING, pending[0].localEchoStatus)
		assertEquals(PENDING, pending[1].localEchoStatus)

		connector.sendResult = true
		work.removeAt(0).run()
		work.removeAt(0).run()
		val completed = messageState(activity).messages
		assertEquals(SENT, completed[0].localEchoStatus)
		assertEquals(SENT, completed[1].localEchoStatus)
	}

	@Test fun testRetrySendIgnoredForNonFailedOrNonTextMessages() {
		val work = mutableListOf<Runnable>()
		val connector = FakeTextConnector(sendResult = true)
		val activity = buildActivityForTextSend(connector, work)
		val sentItem = sendFailingText(activity, work, "sent")
		assertEquals(SENT, sentItem.localEchoStatus)
		work.clear()

		// Ignored for SENT item
		activity.onRetrySendClicked(sentItem)
		assertTrue(work.isEmpty())
		assertEquals(SENT, messageState(activity).messages.single().localEchoStatus)

		// Ignored for incoming item
		val incoming = sentItem.copy(isOutgoing = false, localEchoStatus = FAILED)
		activity.onRetrySendClicked(incoming)
		assertTrue(work.isEmpty())

		// Ignored for non-text item
		val media = sentItem.copy(type = ConnectorMessageType.PHOTO, localEchoStatus = FAILED)
		activity.onRetrySendClicked(media)
		assertTrue(work.isEmpty())
	}

	private class FakeReplyConnector(var sendResult: Boolean = true) :
		ReadOnlyConnector,
		ConnectorTextSender,
		ConnectorReplySender {
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())
		val sentTexts = mutableListOf<String>()
		val sentReplies = mutableListOf<Pair<String, String>>()
		override fun sendText(threadId: String, text: String) = sendResult.also { sentTexts += text }
		override fun sendReply(threadId: String, replyToMessageId: String, text: String) =
			sendResult.also { sentReplies += replyToMessageId to text }
	}

	private fun buildActivityForReply(
		connector: FakeReplyConnector,
		work: MutableList<Runnable>,
	): Pair<ConnectorConversationActivity, TextView> {
		val activity = buildActivityForTextSend(connector, work)
		val preview = TextView(activity)
		setField(activity, "replySender", connector)
		setField(activity, "replyBar", FrameLayout(activity))
		setField(activity, "replyPreview", preview)
		return activity to preview
	}

	private fun selectReply(
		activity: ConnectorConversationActivity,
		item: ConnectorConversationMessageItem,
	) {
		ConnectorConversationActivity::class.java
			.getDeclaredMethod("onReplyClicked", ConnectorConversationMessageItem::class.java)
			.apply { isAccessible = true }
			.invoke(activity, item)
	}

	@Test fun rejectedSendRestoresComposeAndPreservesReplyForNextSend() {
		val work = mutableListOf<Runnable>()
		val connector = FakeReplyConnector()
		val (activity, _) = buildActivityForReply(connector, work)
		selectReply(activity, server.copy(isOutgoing = false, connectorMessageId = "parent"))
		val compose = getField(activity, "composeText") as EditText
		compose.setText("answer")
		val send = ConnectorConversationActivity::class.java.getDeclaredMethod("onSendClicked")
		send.isAccessible = true
		val executor = activity.ioExecutor
		activity.ioExecutor = Executor { throw RejectedExecutionException() }

		send.invoke(activity)

		assertTrue(connector.sentTexts.isEmpty())
		assertTrue(connector.sentReplies.isEmpty())
		assertEquals(FAILED, echoStatus(activity))
		assertEquals(false, getField(activity, "sendInFlight"))
		assertTrue(compose.isEnabled)
		assertEquals("answer", compose.text.toString())

		activity.ioExecutor = executor
		send.invoke(activity)
		work.removeAt(0).run()
		assertEquals(listOf("parent" to "answer"), connector.sentReplies)
		assertEquals(SENT, messageState(activity).messages.last().localEchoStatus)
	}

	@Test fun rejectedRetryReleasesEchoForAnotherAttempt() {
		val work = mutableListOf<Runnable>()
		val connector = FakeReplyConnector(sendResult = false)
		val (activity, _) = buildActivityForReply(connector, work)
		val failed = sendFailingText(activity, work)
		connector.sendResult = true
		val executor = activity.ioExecutor
		activity.ioExecutor = Executor { throw RejectedExecutionException() }

		activity.onRetrySendClicked(failed)

		assertEquals(listOf("retry"), connector.sentTexts)
		assertTrue(connector.sentReplies.isEmpty())
		assertEquals(FAILED, echoStatus(activity))
		assertTrue((getField(activity, "inFlightRetryIds") as Set<*>).isEmpty())

		activity.ioExecutor = executor
		activity.onRetrySendClicked(failed)
		work.removeAt(0).run()
		assertEquals(listOf("retry", "retry"), connector.sentTexts)
		assertEquals(SENT, echoStatus(activity))
	}

	@Test fun selectedReplySendsReplyRelationAndClearsAfterSuccess() {
		val work = mutableListOf<Runnable>()
		val connector = FakeReplyConnector()
		val (activity, preview) = buildActivityForReply(connector, work)
		selectReply(activity, server.copy(isOutgoing = false, connectorMessageId = "\$parent"))
		assertEquals("Replying to: hello", preview.text.toString())

		sendFailingText(activity, work, "answer")

		assertEquals(listOf("\$parent" to "answer"), connector.sentReplies)
		assertTrue(connector.sentTexts.isEmpty())
		assertTrue(messageState(activity).messages.last().isReply)
		assertNull(getField(activity, "replyTarget"))
		assertEquals("", preview.text.toString())
	}

	@Test fun cancelledReplySendsOrdinaryText() {
		val work = mutableListOf<Runnable>()
		val connector = FakeReplyConnector()
		val (activity, _) = buildActivityForReply(connector, work)
		selectReply(activity, server.copy(isOutgoing = false, connectorMessageId = "\$parent"))
		activity.setReplyTarget(null)

		sendFailingText(activity, work, "plain")

		assertEquals(listOf("plain"), connector.sentTexts)
		assertTrue(connector.sentReplies.isEmpty())
		assertFalse(messageState(activity).messages.last().isReply)
	}

	@Test fun failedReplyKeepsSelectionAndRetriesAsReply() {
		val work = mutableListOf<Runnable>()
		val connector = FakeReplyConnector(sendResult = false)
		val (activity, _) = buildActivityForReply(connector, work)
		selectReply(activity, server.copy(isOutgoing = false, connectorMessageId = "\$parent"))

		val failed = sendFailingText(activity, work, "answer")
		assertEquals("\$parent", (getField(activity, "replyTarget") as ConnectorReplyTarget).messageId)
		connector.sendResult = true
		activity.onRetrySendClicked(failed)
		work.removeAt(0).run()

		assertEquals(listOf("\$parent" to "answer", "\$parent" to "answer"), connector.sentReplies)
		assertTrue(connector.sentTexts.isEmpty())
	}

	@Test fun localEchoesAndDeletedRowsCannotBeRepliedTo() {
		val work = mutableListOf<Runnable>()
		val (activity, _) = buildActivityForReply(FakeReplyConnector(), work)
		selectReply(activity, server.copy(localEchoStatus = FAILED))
		selectReply(activity, server.copy(type = ConnectorMessageType.DELETED))
		assertNull(getField(activity, "replyTarget"))
	}

	@Test fun replyPreviewIsSingleLineAndBounded() {
		assertEquals("a b", ConnectorReplyTarget.boundedPreview(" a\n\n b "))
		val long = ConnectorReplyTarget.boundedPreview("x".repeat(200))
		assertEquals(ConnectorReplyTarget.MAX_PREVIEW_CODE_POINTS + 1, long.length)
		assertTrue(long.endsWith("…"))
	}
}
