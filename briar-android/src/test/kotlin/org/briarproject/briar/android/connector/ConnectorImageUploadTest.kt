package org.briarproject.briar.android.connector

import android.app.Application
import android.content.ContentProvider
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.fragment.app.DialogFragment
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.bramble.test.SettableClock
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorImageSender
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageReadResult.Success
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.briarproject.briar.matrix.MatrixRoomConnector
import org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.FakeTimelineEventSpec
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.RoomException
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.matrix.rustcomponents.sdk.UploadSource
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorImageUploadTest {
	@get:Rule val rule = InstantTaskExecutorRule()
	private val roomId = "!open:example.org"
	private val selection = "content://picker/image/1"

	@After fun reset() {
		FakeMatrixSdkState.reset()
	}

	@Test fun pickedImageReachesOpenRoomAndRendersPhotoAfterJoin() {
		val connector = connector()
		val state = ConnectorImageUploadState()
		assertTrue(connector.isAuthorized())
		assertTrue(state.begin(selection))
		assertFalse(state.begin("content://picker/image/2"))
		FakeMatrixSdkState.onImageJoined = {
			FakeMatrixSdkState.timelineDiffsToReturn = listOf(
				TimelineDiff.Reset(
					listOf(
						TimelineItem(
							FakeTimelineEventSpec(
								EventOrTransactionId.EventId("\$image"),
								"@self:example.org",
								"image.png",
								1000uL,
								true,
								MessageType.Image,
							),
						),
					),
				),
			)
		}
		val bytes = byteArrayOf(1, 2, 3)
		state.complete(
			sendConnectorImage(connector, roomId, "image/png", "image.png") {
				ByteArrayInputStream(bytes)
			},
		)
		assertEquals(ConnectorImageUploadState.Status.SENT, state.status.value)
		assertNull(state.pendingImage)
		assertEquals(listOf(roomId), FakeMatrixSdkState.closedRoomHandles)
		val source = FakeMatrixSdkState.lastSendImageParams!!.source as UploadSource.Data
		assertArrayEquals(bytes, source.bytes)
		assertEquals("image.png", source.filename)
		assertEquals("image/png", FakeMatrixSdkState.lastSendImageInfo!!.mimetype)
		assertEquals(3uL, FakeMatrixSdkState.lastSendImageInfo!!.size)
		assertNull(FakeMatrixSdkState.lastSendImageParams!!.caption)
		val messages = (connector.getRecentMessageReadResult(roomId, 50) as Success).messages
		val row = ConnectorConversationMessageItem.fromMessages(messages).single()
		assertEquals(ConnectorMessageType.PHOTO, row.type)
		val view = LayoutInflater.from(RuntimeEnvironment.getApplication())
			.inflate(R.layout.list_item_connector_message, null)
		ConnectorConversationAdapter.MessageViewHolder(view).bind(row)
		assertEquals(
			view.resources.getString(R.string.connector_message_photo),
			view.findViewById<TextView>(R.id.connectorMessageText).text.toString(),
		)
	}

	@Test fun failedSendRetainsSelectionForExplicitRetry() {
		val connector = connector()
		val state = ConnectorImageUploadState()
		state.begin(selection)
		FakeMatrixSdkState.joinFailureToThrow = RoomException.Generic("failure")
		state.complete(
			sendConnectorImage(connector, roomId, "image/png", "image.png") {
				ByteArrayInputStream(byteArrayOf(1))
			},
		)
		assertEquals(ConnectorImageUploadState.Status.FAILED, state.status.value)
		assertEquals(selection, state.pendingImage)
		val restored = ConnectorImageUploadState()
		restored.restore(state.pendingImage)
		assertEquals(ConnectorImageUploadState.Status.FAILED, restored.status.value)
		FakeMatrixSdkState.joinFailureToThrow = null
		assertTrue(restored.begin(restored.pendingImage!!))
		restored.complete(
			sendConnectorImage(connector, roomId, "image/png", "image.png") {
				ByteArrayInputStream(byteArrayOf(1))
			},
		)
		assertEquals(ConnectorImageUploadState.Status.SENT, restored.status.value)
		assertNull(restored.pendingImage)
	}

	@Test fun oversizedOrNonImageProviderContentNeverReachesSdk() {
		val connector = connector()
		var closed = false
		assertFalse(
			sendConnectorImage(connector, roomId, "image/png", "image.png") {
				object : ByteArrayInputStream(ByteArray(ConnectorImageSender.MAX_IMAGE_BYTES + 1)) {
					override fun close() {
						closed = true
					}
				}
			},
		)
		assertTrue(closed)
		assertFalse(
			sendConnectorImage(connector, roomId, "text/plain", "image.png") {
				error("Non-image streams must not be opened")
			},
		)
		assertEquals(0, FakeMatrixSdkState.sendImageCallCount)
	}

	@Test fun acknowledgeResetsSentStatusSoRotationDoesNotReplayIt() {
		val state = ConnectorImageUploadState()
		state.begin(selection)
		state.complete(true)
		assertEquals(ConnectorImageUploadState.Status.SENT, state.status.value)

		state.acknowledge()

		assertEquals(ConnectorImageUploadState.Status.IDLE, state.status.value)
		assertNull(state.pendingImage)
	}

	@Test fun acknowledgeResetsFailedStatusButKeepsSelectionForRetry() {
		val state = ConnectorImageUploadState()
		state.begin(selection)
		state.complete(false)

		state.acknowledge()

		assertEquals(ConnectorImageUploadState.Status.IDLE, state.status.value)
		assertEquals(selection, state.pendingImage)
	}

	@Test fun acknowledgeIsANoOpWhileSendingSoAnInFlightUploadSurvivesRecreation() {
		val state = ConnectorImageUploadState()
		state.begin(selection)

		state.acknowledge()

		assertEquals(ConnectorImageUploadState.Status.SENDING, state.status.value)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun imageIsReadAndSentOnlyAfterConfirmAcrossRecreation() = with(AttachmentConfirmHarness()) {
		val first = open()
		pickImage(first)
		assertEquals(text(R.string.connector_attach_confirm_image), message(first))
		val second = recreate(first)
		assertEquals(text(R.string.connector_attach_confirm_image), message(second))
		Mockito.verify(provider, Mockito.never()).getType(image)
		assertEquals(0, connector.imageSends)

		click(second, DialogInterface.BUTTON_POSITIVE)

		assertEquals(1, connector.imageSends)
		assertNull(dialog(recreate(second)))
		assertEquals(1, connector.imageSends)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun cancelledImageIsNeverReadOrSent() = with(AttachmentConfirmHarness()) {
		val activity = open()
		pickImage(activity)

		click(activity, DialogInterface.BUTTON_NEGATIVE)

		assertNull(dialog(recreate(activity)))
		Mockito.verify(provider, Mockito.never()).getType(image)
		assertEquals(0, connector.imageSends)
	}

	@Test
	@Config(application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun retryingAFailedImageDoesNotAskAgain() = with(AttachmentConfirmHarness()) {
		connector.succeed = false
		val activity = open()
		pickImage(activity)
		click(activity, DialogInterface.BUTTON_POSITIVE)
		assertEquals(1, connector.imageSends)

		connector.succeed = true
		shadowOf(activity.get().contentResolver)
			.registerInputStream(image, Replayable { byteArrayOf(1).inputStream() })
		retry(activity)

		assertNull(dialog(activity))
		assertEquals(2, connector.imageSends)
	}

	private fun connector(): MatrixRoomConnector {
		val client = ReflectiveMatrixHomeserverDiscoveryClient()
		assertEquals(
			MatrixAuthSession.RecoverableErrorDetail.NONE,
			client.login("https://matrix.example.org", "alice", "password"),
		)
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec(roomId))
		val auth = object : MatrixAuthSession {
			override fun getSnapshot() =
				MatrixAuthSession.Snapshot(MatrixAuthState.READY, MatrixAuthSession.RecoverableErrorDetail.NONE)
			override fun start() {}
			override fun submitHomeserver(homeserverUrl: String) {}
			override fun submitCredentials(username: String, password: String) {}
			override fun logout() {}
			override fun close() {}
		}
		return MatrixRoomConnector(client, auth, client, client, SettableClock(AtomicLong(0L)))
	}
}

/** Robolectric hands out one stream per URI, so each new read opens its source again. */
internal class Replayable(private val source: () -> InputStream) : InputStream() {
	private var current: InputStream? = null

	override fun read(): Int = stream().read()

	override fun read(buffer: ByteArray, off: Int, len: Int) = stream().read(buffer, off, len)

	override fun close() {
		current = null
	}

	private fun stream() = current ?: source().also { current = it }
}

/** A launched conversation with a synthetic media connector and picker. */
internal class AttachmentConfirmHarness {
	val roomId = "!open:example.org"
	val roomName = "Synthetic room"
	val image = Uri.parse("content://picker/image/1")
	val file = Uri.parse("content://picker/file/1")
	val provider = Mockito.mock(ContentProvider::class.java)
	val connector = MediaConnector()

	init {
		val context = RuntimeEnvironment.getApplication()
		// Lets ActivityController.recreate() build the replacement activity with a theme.
		context.setTheme(R.style.BriarTheme)
		Localizer.initialize(context.getSharedPreferences("test", 0))
		val app = context as ConnectorConversationActivityTest.LifecycleApplication
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })
		`when`(provider.getType(image)).thenReturn("image/png")
		`when`(provider.getType(file)).thenReturn("text/plain")
		ShadowContentResolver.registerProviderInternal("picker", provider)
	}

	fun pickImage(on: ActivityController<ConnectorConversationActivity>) {
		shadowOf(on.get().contentResolver).registerInputStream(
			image,
			Replayable {
				byteArrayOf(1).inputStream()
			},
		)
		pick(on, "onImagePicked", image)
	}

	fun pickFile(on: ActivityController<ConnectorConversationActivity>) {
		shadowOf(on.get().contentResolver).registerInputStream(file, byteArrayOf(1).inputStream())
		on.get().findViewById<View>(R.id.connectorConversationFileButton).performClick()
		pick(on, "onFilePicked", file)
	}

	fun pick(on: ActivityController<ConnectorConversationActivity>, callback: String, uri: Uri) {
		val method = ConnectorConversationActivity::class.java
			.getDeclaredMethod(callback, Uri::class.java)
		method.isAccessible = true
		method.invoke(on.get(), uri)
		ShadowLooper.idleMainLooper()
	}

	fun dialog(on: ActivityController<ConnectorConversationActivity>) = (
		on.get().supportFragmentManager
			.findFragmentByTag(ConnectorAttachmentConfirmDialogFragment.TAG) as? DialogFragment
		)?.dialog as? AlertDialog

	fun message(on: ActivityController<ConnectorConversationActivity>) =
		dialog(on)!!.findViewById<TextView>(android.R.id.message)!!.text.toString()

	fun text(res: Int) = RuntimeEnvironment.getApplication().getString(res, roomName)

	fun click(on: ActivityController<ConnectorConversationActivity>, button: Int) {
		dialog(on)!!.getButton(button).performClick()
		ShadowLooper.idleMainLooper()
	}

	fun retry(on: ActivityController<ConnectorConversationActivity>) {
		on.get().findViewById<View>(com.google.android.material.R.id.snackbar_action).performClick()
		ShadowLooper.idleMainLooper()
	}

	fun attachButton(on: ActivityController<ConnectorConversationActivity>) =
		on.get().findViewById<ImageButton>(R.id.connectorConversationAttachButton)

	fun intent(threadId: String) = Intent(
		RuntimeEnvironment.getApplication(),
		ConnectorConversationActivity::class.java,
	)
		.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
		.putExtra(ConnectorConversationActivity.THREAD_ID, threadId)
		.putExtra(ConnectorConversationActivity.THREAD_TITLE, roomName)

	fun open(state: Bundle? = null) =
		Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent(roomId)).also {
			it.get().setTheme(R.style.BriarTheme)
			it.create(state).start().resume().visible()
			ShadowLooper.idleMainLooper()
		}

	/** A configuration change: ViewModels are retained, views and fragments are rebuilt. */
	fun recreate(
		on: ActivityController<ConnectorConversationActivity>,
	): ActivityController<ConnectorConversationActivity> {
		on.recreate()
		ShadowLooper.idleMainLooper()
		return on
	}

	class MediaConnector :
		ReadOnlyConnector,
		ConnectorImageSender,
		ConnectorFileSender {
		var succeed = true
		var imageSends = 0
		var fileSends = 0
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = true
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())
		override fun sendImage(
			threadId: String,
			imageBytes: ByteArray,
			fileName: String,
			mimeType: String,
		) = succeed.also { imageSends++ }
		override fun prepareFileSend(threadId: String) =
			ConnectorFileSender.PreparedFileSend { _, _, _ -> succeed.also { fileSends++ } }
	}
}
