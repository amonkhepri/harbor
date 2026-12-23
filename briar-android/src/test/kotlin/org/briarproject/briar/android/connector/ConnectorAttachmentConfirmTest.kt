package org.briarproject.briar.android.connector

import android.content.ContentProvider
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.DialogFragment
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.api.connector.ConnectorFileSender
import org.briarproject.briar.api.connector.ConnectorImageSender
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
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
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class ConnectorAttachmentConfirmTest {
	private val roomId = "!open:example.org"
	private val roomName = "Synthetic room"
	private val image = Uri.parse("content://picker/image/1")
	private val file = Uri.parse("content://picker/file/1")
	private val provider = Mockito.mock(ContentProvider::class.java)
	private val connector = MediaConnector()

	@Before fun setUp() {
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

	@Test fun imageIsReadAndSentOnlyAfterConfirmAcrossRecreation() {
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

	@Test fun cancelledImageIsNeverReadOrSent() {
		val activity = open()
		pickImage(activity)

		click(activity, DialogInterface.BUTTON_NEGATIVE)

		assertNull(dialog(recreate(activity)))
		Mockito.verify(provider, Mockito.never()).getType(image)
		assertEquals(0, connector.imageSends)
	}

	@Test fun fileIsSentOnceOnlyAfterConfirmAcrossRecreation() {
		val first = open()
		pickFile(first)
		val second = recreate(first)
		assertEquals(text(R.string.connector_attach_confirm_file), message(second))
		assertEquals(false, attachButton(second).isEnabled)
		assertEquals(0, connector.fileSends)

		click(second, DialogInterface.BUTTON_POSITIVE)

		assertEquals(1, connector.fileSends)
		assertNull(dialog(recreate(second)))
		assertEquals(1, connector.fileSends)
	}

	@Test fun cancelledFileIsDiscardedAndComposerIsReleased() {
		val activity = open()
		pickFile(activity)

		click(activity, DialogInterface.BUTTON_NEGATIVE)

		assertEquals(true, attachButton(activity).isEnabled)
		assertNull(dialog(recreate(activity)))
		Mockito.verify(provider, Mockito.never()).getType(file)
		assertEquals(0, connector.fileSends)
	}

	@Test fun roomSwitchDiscardsTheUnconfirmedFile() {
		val activity = open()
		pickFile(activity)

		activity.newIntent(intent("!other:example.org"))
		ShadowLooper.idleMainLooper()

		assertNull(dialog(activity))
		assertEquals(true, attachButton(activity).isEnabled)
		assertEquals(0, connector.fileSends)
	}

	@Test fun retryingAFailedImageDoesNotAskAgain() {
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

	@Test fun retryingAFailedFileDoesNotAskAgain() {
		connector.succeed = false
		val activity = open()
		pickFile(activity)
		click(activity, DialogInterface.BUTTON_POSITIVE)
		assertEquals(1, connector.fileSends)

		connector.succeed = true
		retry(activity)

		assertNull(dialog(activity))
		assertEquals(2, connector.fileSends)
	}

	@Test fun fileConfirmationRestoredWithoutItsSessionSendsNothing() {
		val first = open()
		pickFile(first)
		val saved = Bundle()
		first.saveInstanceState(saved).pause().stop().destroy()
		val restored = open(saved)

		click(restored, DialogInterface.BUTTON_POSITIVE)

		assertEquals(0, connector.fileSends)
		assertEquals(true, attachButton(restored).isEnabled)
	}

	private fun pickImage(on: ActivityController<ConnectorConversationActivity>) {
		shadowOf(on.get().contentResolver).registerInputStream(image, byteArrayOf(1).inputStream())
		pick(on, "onImageChosen", image)
	}

	private fun pickFile(on: ActivityController<ConnectorConversationActivity>) {
		shadowOf(on.get().contentResolver).registerInputStream(file, byteArrayOf(1).inputStream())
		on.get().findViewById<View>(R.id.connectorConversationFileButton).performClick()
		pick(on, "onFileChosen", file)
	}

	private fun pick(
		on: ActivityController<ConnectorConversationActivity>,
		callback: String,
		uri: Uri,
	) {
		val method = ConnectorConversationActivity::class.java
			.getDeclaredMethod(callback, Uri::class.java)
		method.isAccessible = true
		method.invoke(on.get(), uri)
		ShadowLooper.idleMainLooper()
	}

	private fun dialog(on: ActivityController<ConnectorConversationActivity>) = (
		on.get().supportFragmentManager
			.findFragmentByTag(ConnectorAttachmentConfirmDialogFragment.TAG) as? DialogFragment
		)?.dialog as? AlertDialog

	private fun message(on: ActivityController<ConnectorConversationActivity>) =
		dialog(on)!!.findViewById<TextView>(android.R.id.message)!!.text.toString()

	private fun text(res: Int) = RuntimeEnvironment.getApplication().getString(res, roomName)

	private fun click(on: ActivityController<ConnectorConversationActivity>, button: Int) {
		dialog(on)!!.getButton(button).performClick()
		ShadowLooper.idleMainLooper()
	}

	private fun retry(on: ActivityController<ConnectorConversationActivity>) {
		on.get().findViewById<View>(com.google.android.material.R.id.snackbar_action).performClick()
		ShadowLooper.idleMainLooper()
	}

	private fun attachButton(on: ActivityController<ConnectorConversationActivity>) =
		on.get().findViewById<ImageButton>(R.id.connectorConversationAttachButton)

	private fun intent(threadId: String) = Intent(
		RuntimeEnvironment.getApplication(),
		ConnectorConversationActivity::class.java,
	)
		.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
		.putExtra(ConnectorConversationActivity.THREAD_ID, threadId)
		.putExtra(ConnectorConversationActivity.THREAD_TITLE, roomName)

	private fun open(state: Bundle? = null) =
		Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent(roomId)).also {
			it.get().setTheme(R.style.BriarTheme)
			it.create(state).start().resume().visible()
			ShadowLooper.idleMainLooper()
		}

	/** A configuration change: ViewModels are retained, views and fragments are rebuilt. */
	private fun recreate(
		on: ActivityController<ConnectorConversationActivity>,
	): ActivityController<ConnectorConversationActivity> {
		on.recreate()
		ShadowLooper.idleMainLooper()
		return on
	}

	private class MediaConnector :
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
