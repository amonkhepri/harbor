package org.briarproject.briar.android.connector

import android.Manifest
import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.result.ActivityResult
import androidx.appcompat.app.AlertDialog
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.core.content.FileProvider
import androidx.fragment.app.DialogFragment
import java.io.ByteArrayInputStream
import java.io.File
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
		FileProvider::class.java.getDeclaredField("sCache")
			.apply { isAccessible = true }
			.let { (it.get(null) as? MutableMap<*, *>)?.clear() }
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
			.registerInputStream(image, byteArrayOf(1).inputStream())
		retry(activity)

		assertNull(dialog(activity))
		assertEquals(2, connector.imageSends)
	}

	@Test
	@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun takePhotoChecksPermissionAndMissingCamera() = with(AttachmentConfirmHarness()) {
		val app = RuntimeEnvironment.getApplication()
		shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
		val activity = open()
		chooseTakePhoto(activity)
		val perm = shadowOf(activity.get()).nextStartedActivity
		assertEquals("android.content.pm.action.REQUEST_PERMISSIONS", perm.action)
		assertArrayEquals(
			arrayOf(Manifest.permission.CAMERA),
			perm.getStringArrayExtra("android.content.pm.extra.REQUEST_PERMISSIONS_NAMES"),
		)
		assertTrue(captureDirs(activity).isEmpty())
		activity.get().onCameraPermissionResult(false)
		ShadowLooper.idleMainLooper()
		assertNull(shadowOf(activity.get()).nextStartedActivity)
		assertTrue(captureDirs(activity).isEmpty())
		shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
		chooseTakePhoto(activity)
		assertNull(shadowOf(activity.get()).nextStartedActivity)
		assertTrue(captureDirs(activity).isEmpty())
	}

	@Test
	@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun takePhotoGrantsFileProviderSurvivesRecreationAndCleansUp() = with(AttachmentConfirmHarness()) {
		val activity = openWithCamera()
		chooseTakePhoto(activity)
		val intent = shadowOf(activity.get()).nextStartedActivity
		assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, intent.action)
		@Suppress("DEPRECATION")
		val outUri = intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT)!!
		assertEquals("content", outUri.scheme)
		assertEquals("${activity.get().packageName}.connector.fileprovider", outUri.authority)
		assertEquals(outUri, intent.clipData!!.getItemAt(0).uri)
		assertTrue(intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
		assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
		val dir = captureDirs(activity).single()
		val photo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
		File(dir, "photo.jpg").writeBytes(photo)
		val saved = Bundle().also(activity::saveInstanceState)
		assertEquals(dir.name, saved.getString(ConnectorConversationActivity.STATE_PENDING_CAPTURE))
		val recreated = recreate(activity)
		assertTrue(File(dir, "photo.jpg").isFile)
		capture(recreated, Activity.RESULT_OK, launch = false)
		assertTrue(dialog(recreated)!!.isShowing)
		assertEquals(0, connector.imageSends)
		click(recreated, DialogInterface.BUTTON_POSITIVE)
		assertEquals(1, connector.imageSends)
		assertArrayEquals(photo, connector.lastImageBytes)
		assertTrue(captureDirs(recreated).isEmpty())
	}

	@Test
	@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun takePhotoCleansUpOnCancelOversizeAndRetry() = with(AttachmentConfirmHarness()) {
		val activity = openWithCamera()
		capture(activity, Activity.RESULT_CANCELED)
		assertNull(dialog(activity))
		assertTrue(captureDirs(activity).isEmpty())
		capture(activity, Activity.RESULT_OK, byteArrayOf(1, 2, 3))
		click(activity, DialogInterface.BUTTON_NEGATIVE)
		assertEquals(0, connector.imageSends)
		assertTrue(captureDirs(activity).isEmpty())
		capture(activity, Activity.RESULT_OK, ByteArray(ConnectorImageSender.MAX_IMAGE_BYTES + 1))
		assertFalse(dialog(activity)!!.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled)
		click(activity, DialogInterface.BUTTON_NEGATIVE)
		assertEquals(0, connector.imageSends)
		assertTrue(captureDirs(activity).isEmpty())
		connector.succeed = false
		capture(activity, Activity.RESULT_OK, byteArrayOf(4, 5, 6))
		click(activity, DialogInterface.BUTTON_POSITIVE)
		assertEquals(1, connector.imageSends)
		assertEquals(1, captureDirs(activity).size)
		connector.succeed = true
		retry(activity)
		assertEquals(2, connector.imageSends)
		assertTrue(captureDirs(activity).isEmpty())
	}

	@Test
	@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun takePhotoSurvivesNonFinishingDestroyAndCleansUpOnFinish() = with(AttachmentConfirmHarness()) {
		val activity = openWithCamera()
		chooseTakePhoto(activity)
		val dir = captureDirs(activity).single()
		val saved = saveAndDestroy(activity)
		assertTrue(dir.isDirectory)
		ConnectorConversationActivity.sweepOrphanedDownloads(RuntimeEnvironment.getApplication().cacheDir)
		assertTrue(dir.isDirectory)
		val photo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
		File(dir, "photo.jpg").writeBytes(photo)
		val restored = open(saved)
		capture(restored, Activity.RESULT_OK, launch = false)
		assertTrue(dialog(restored)!!.isShowing)
		click(restored, DialogInterface.BUTTON_POSITIVE)
		assertEquals(1, connector.imageSends)
		assertArrayEquals(photo, connector.lastImageBytes)
		assertTrue(captureDirs(restored).isEmpty())

		val finishing = openWithCamera()
		chooseTakePhoto(finishing)
		saveAndDestroy(finishing, finish = true)
		assertTrue(captureDirs(finishing).isEmpty())
	}

	@Test
	@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun takePhotoSurvivesProcessDeathDuringConfirmAndFailedRetry() = with(AttachmentConfirmHarness()) {
		val photo = byteArrayOf(1, 2, 3, 4)
		val first = openWithCamera()
		capture(first, Activity.RESULT_OK, photo)
		val afterConfirmDeath = open(saveAndDestroy(first, clearProcessDirs = true))
		assertTrue(dialog(afterConfirmDeath)!!.isShowing)
		click(afterConfirmDeath, DialogInterface.BUTTON_POSITIVE)
		assertEquals(1, connector.imageSends)
		assertArrayEquals(photo, connector.lastImageBytes)
		assertTrue(captureDirs(afterConfirmDeath).isEmpty())

		connector.succeed = false
		val retryPhoto = byteArrayOf(5, 6, 7)
		capture(afterConfirmDeath, Activity.RESULT_OK, retryPhoto)
		click(afterConfirmDeath, DialogInterface.BUTTON_POSITIVE)
		assertEquals(2, connector.imageSends)
		val afterRetryDeath = open(saveAndDestroy(afterConfirmDeath, clearProcessDirs = true))
		assertEquals(1, captureDirs(afterRetryDeath).size)
		connector.succeed = true
		retry(afterRetryDeath)
		assertEquals(3, connector.imageSends)
		assertArrayEquals(retryPhoto, connector.lastImageBytes)
		assertTrue(captureDirs(afterRetryDeath).isEmpty())

		capture(afterRetryDeath, Activity.RESULT_OK, byteArrayOf(8, 9))
		val afterCancelDeath = open(saveAndDestroy(afterRetryDeath, clearProcessDirs = true))
		click(afterCancelDeath, DialogInterface.BUTTON_NEGATIVE)
		assertEquals(3, connector.imageSends)
		assertTrue(captureDirs(afterCancelDeath).isEmpty())

		capture(afterCancelDeath, Activity.RESULT_OK, byteArrayOf(8, 9))
		val evictedDir = captureDirs(afterCancelDeath).single()
		val evictedSaved = saveAndDestroy(afterCancelDeath, clearProcessDirs = true)
		evictedDir.deleteRecursively()
		val evicted = open(evictedSaved)
		assertNull(dialog(evicted))
		assertEquals(text(R.string.connector_take_photo_failed), snackbarText(evicted))

		val pendingIo = mutableListOf<Runnable>()
		capture(evicted, Activity.RESULT_OK, byteArrayOf(1, 2, 3))
		evicted.get().ioExecutor = Executor(pendingIo::add)
		click(evicted, DialogInterface.BUTTON_POSITIVE)
		assertEquals(3, connector.imageSends)
		val sentSaved = saveAndDestroy(evicted, clearProcessDirs = true) {
			while (pendingIo.isNotEmpty()) pendingIo.removeAt(0).run()
			ShadowLooper.idleMainLooper()
		}
		assertEquals(4, connector.imageSends)
		assertTrue(captureDirs(evicted).isEmpty())
		val afterSentDeath = open(sentSaved)
		assertNull(snackbarText(afterSentDeath))
		assertNull(dialog(afterSentDeath))
	}

	@Test
	@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun takePhotoSurvivesProcessDeathBeforeSessionIsAuthorized() = with(AttachmentConfirmHarness()) {
		val photo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2)
		val first = openWithCamera()
		chooseTakePhoto(first)
		val dir = captureDirs(first).single()
		val saved = saveAndDestroy(first, clearProcessDirs = true)
		File(dir, "photo.jpg").writeBytes(photo)

		connector.authorized = false
		val restored = Robolectric.buildActivity(
			ConnectorConversationActivity::class.java,
			intent(roomId),
		).also {
			it.get().setTheme(R.style.BriarTheme)
			it.create(saved).start()
		}
		capture(restored, Activity.RESULT_OK, launch = false)
		restored.resume().visible()
		ShadowLooper.idleMainLooper()
		assertEquals(listOf(dir), captureDirs(restored))
		assertTrue(dialog(restored)!!.isShowing)
		assertNull(snackbarText(restored))
		assertEquals(0, connector.imageSends)

		val recreated = recreate(restored)
		assertEquals(listOf(dir), captureDirs(recreated))
		assertTrue(dialog(recreated)!!.isShowing)

		connector.authorized = true
		click(recreated, DialogInterface.BUTTON_POSITIVE)
		assertEquals(1, connector.imageSends)
		assertArrayEquals(photo, connector.lastImageBytes)
		assertTrue(captureDirs(recreated).isEmpty())

		val retryPhoto = byteArrayOf(3, 4, 5)
		chooseTakePhoto(recreated)
		val retryDir = captureDirs(recreated).single()
		val retrySaved = saveAndDestroy(recreated, clearProcessDirs = true)
		File(retryDir, "photo.jpg").writeBytes(retryPhoto)

		connector.authorized = false
		val unauthorized = open(retrySaved)
		capture(unauthorized, Activity.RESULT_OK, launch = false)
		click(unauthorized, DialogInterface.BUTTON_POSITIVE)
		assertEquals(1, connector.imageSends)
		assertEquals(listOf(retryDir), captureDirs(unauthorized))
		assertEquals(text(R.string.connector_image_failed), snackbarText(unauthorized))

		connector.authorized = true
		retry(unauthorized)
		assertEquals(2, connector.imageSends)
		assertArrayEquals(retryPhoto, connector.lastImageBytes)
		assertTrue(captureDirs(unauthorized).isEmpty())
	}

	@Test
	@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
	fun roomSwitchDropsPendingAndInFlightImageRetryForOldRoom() = with(AttachmentConfirmHarness()) {
		fun switchTo(on: ActivityController<ConnectorConversationActivity>, nextRoom: String) {
			ConnectorConversationActivity::class.java
				.getDeclaredMethod("onNewIntent", Intent::class.java)
				.apply { isAccessible = true }
				.invoke(on.get(), intent(nextRoom))
			ShadowLooper.idleMainLooper()
		}

		connector.succeed = false
		val activity = openWithCamera()
		pickImage(activity)
		click(activity, DialogInterface.BUTTON_POSITIVE)
		assertEquals(listOf(roomId), connector.sentImageThreads)
		assertEquals(text(R.string.connector_image_failed), snackbarText(activity))

		val room2 = "!second:example.org"
		switchTo(activity, room2)
		val state = androidx.lifecycle.ViewModelProvider(activity.get())[
			ConnectorImageUploadState::class.java,
		]
		assertNull(state.pendingImage)
		assertNull(snackbarText(activity))
		assertTrue(attachButton(activity).isEnabled)

		val pendingIo = mutableListOf<Runnable>()
		capture(activity, Activity.RESULT_OK, byteArrayOf(7, 8, 9))
		val previousExecutor = activity.get().ioExecutor
		activity.get().ioExecutor = Executor(pendingIo::add)
		click(activity, DialogInterface.BUTTON_POSITIVE)
		assertEquals(1, pendingIo.size)
		assertFalse(attachButton(activity).isEnabled)

		val room3 = "!third:example.org"
		switchTo(activity, room3)
		assertTrue(attachButton(activity).isEnabled)
		assertNull(state.pendingImage)
		activity.get().ioExecutor = previousExecutor
		while (pendingIo.isNotEmpty()) pendingIo.removeAt(0).run()
		ShadowLooper.idleMainLooper()

		assertEquals(listOf(roomId, room2), connector.sentImageThreads)
		assertNull(state.pendingImage)
		assertNull(snackbarText(activity))
		assertTrue(captureDirs(activity).isEmpty())
	}

	private fun snackbarText(on: ActivityController<ConnectorConversationActivity>): String? =
		on.get().findViewById<TextView>(com.google.android.material.R.id.snackbar_text)?.text?.toString()

	private fun saveAndDestroy(
		on: ActivityController<ConnectorConversationActivity>,
		finish: Boolean = false,
		clearProcessDirs: Boolean = false,
		afterSave: () -> Unit = {},
	): Bundle = Bundle().also {
		on.pause().stop().saveInstanceState(it)
		afterSave()
		if (finish) on.get().finish()
		on.destroy()
		ShadowLooper.idleMainLooper()
		if (clearProcessDirs) {
			ConnectorConversationActivity::class.java.getDeclaredField("activeProcessDownloadDirs")
				.apply { isAccessible = true }
				.let { field -> (field.get(null) as MutableSet<*>).clear() }
		}
	}

	private fun AttachmentConfirmHarness.openWithCamera() = open().also {
		val app = RuntimeEnvironment.getApplication()
		shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
		val info = ResolveInfo().apply {
			activityInfo = ActivityInfo().apply {
				packageName = "org.example.cam"
				name = "Cam"
			}
		}
		shadowOf(app.packageManager)
			.addResolveInfoForIntent(Intent(MediaStore.ACTION_IMAGE_CAPTURE), info)
	}

	private fun AttachmentConfirmHarness.capture(
		on: ActivityController<ConnectorConversationActivity>,
		resultCode: Int,
		bytes: ByteArray? = null,
		launch: Boolean = true,
	) {
		if (launch) {
			chooseTakePhoto(on)
			assertEquals(1, captureDirs(on).size)
		}
		if (bytes != null) File(captureDirs(on).single(), "photo.jpg").writeBytes(bytes)
		on.get().onTakePhotoResult(ActivityResult(resultCode, null))
		ShadowLooper.idleMainLooper()
	}

	private fun AttachmentConfirmHarness.chooseTakePhoto(
		on: ActivityController<ConnectorConversationActivity>,
	) {
		attachButton(on).performClick()
		ShadowLooper.idleMainLooper()
		val list = on.get().activeImageSourceDialog!!.listView
		list.performItemClick(list.getChildAt(1), 1, 1L)
		ShadowLooper.idleMainLooper()
	}

	private fun captureDirs(on: ActivityController<ConnectorConversationActivity>): List<File> =
		File(on.get().cacheDir, ConnectorConversationActivity.ATTACHMENTS_DIR_NAME)
			.listFiles { f -> f.name.startsWith("capture-") }?.toList().orEmpty()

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
		shadowOf(on.get().contentResolver).registerInputStream(image, byteArrayOf(1).inputStream())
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
		var authorized = true
		var imageSends = 0
		var fileSends = 0
		var lastImageBytes: ByteArray? = null
		val sentImageThreads = mutableListOf<String>()
		override val source = ConnectorSources.MATRIX
		override fun isEnabled() = true
		override fun isAuthorized() = authorized
		override fun getRecentThreads(limit: Int) = emptyList<ConnectorThread>()
		override fun getRecentMessageReadResult(threadId: String, limit: Int) =
			ConnectorMessageReadResult.Success(emptyList())
		override fun sendImage(
			threadId: String,
			imageBytes: ByteArray,
			fileName: String,
			mimeType: String,
		) = succeed.also {
			lastImageBytes = imageBytes
			sentImageThreads.add(threadId)
			imageSends++
		}
		override fun prepareFileSend(threadId: String) =
			ConnectorFileSender.PreparedFileSend { _, _, _ -> succeed.also { fileSends++ } }
	}
}
