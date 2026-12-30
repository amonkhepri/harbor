package org.briarproject.briar.android.connector

import android.content.ClipData
import android.content.DialogInterface
import android.net.Uri
import android.view.DragEvent
import android.view.View
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import org.briarproject.briar.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = ConnectorConversationActivityTest.LifecycleApplication::class)
class MatrixDropAttachmentTest {
	@get:Rule val rule = InstantTaskExecutorRule()

	private val harness = AttachmentConfirmHarness()
	private val matrix = MatrixPasteDocumentTest.SyntheticMatrixConnector(harness.connector)

	/** Stands in for the system's URI grant, recording when it is taken and released. */
	private val permission =
		Mockito.mock(Class.forName("com.android.internal.view.IDragAndDropPermissions"))

	init {
		val app = RuntimeEnvironment.getApplication()
			as ConnectorConversationActivityTest.LifecycleApplication
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(matrix))
	}

	@After fun reset() = ConnectorDraftStore.clearAll()

	@Test fun droppedImageAndDocumentAreSentOnlyAfterConfirmation() = with(harness) {
		for (uri in listOf(image, file)) {
			val activity = open()
			serve(activity, uri)

			assertTrue(drop(activity, clip(uri)))

			assertNotNull(dialog(activity))
			assertEquals(0, released())
			recreate(activity)
			assertEquals(0, released())
			click(activity, DialogInterface.BUTTON_POSITIVE)
			assertEquals(1, released())
			activity.pause().stop().destroy()
			Mockito.clearInvocations(permission)
		}
		assertEquals(1, connector.imageSends)
		assertEquals(listOf("text/plain"), matrix.sentTypes)
	}

	@Test fun cancellingReleasesThePermissionWithoutSending() = with(harness) {
		for (uri in listOf(image, file)) {
			val activity = open()

			drop(activity, clip(uri), R.id.connectorConversationComposeText)
			click(activity, DialogInterface.BUTTON_NEGATIVE)

			assertNull(dialog(activity))
			assertEquals(1, released())
			activity.pause().stop().destroy()
			Mockito.clearInvocations(permission)
		}
		assertEquals(0, connector.imageSends)
		assertEquals(emptyList<String>(), matrix.sentTypes)
	}

	@Test fun severalItemsAndDeniedPermissionAreRefused() = with(harness) {
		val activity = open()
		val several = clip(file).apply { addItem(ClipData.Item(image)) }

		assertTrue(drop(activity, several))
		assertToast(R.string.connector_drop_one_file)
		assertTrue(drop(activity, clip(file), granted = false))
		assertToast(R.string.connector_drop_denied)

		assertNull(dialog(activity))
		assertEquals(0, released())
	}

	@Test fun plainTextIsLeftToTheDefaultHandling() = with(harness) {
		val activity = open()

		assertFalse(drop(activity, ClipData.newPlainText("t", "hello")))

		assertNull(dialog(activity))
		assertNull(ShadowToast.getTextOfLatestToast())
	}

	@Test fun roomThatCannotSendRefusesTheDrop() = with(harness) {
		val activity = open()
		connector.authorized = false

		drop(activity, clip(file))

		assertToast(R.string.connector_drop_unavailable)
		assertNull(dialog(activity))
		Mockito.verifyNoInteractions(permission)
	}

	private fun clip(uri: Uri) = ClipData.newRawUri("file", uri)

	private fun released() =
		Mockito.mockingDetails(permission).invocations.count { it.method.name == "release" }

	private fun assertToast(res: Int) = assertEquals(
		RuntimeEnvironment.getApplication().getString(res),
		ShadowToast.getTextOfLatestToast(),
	)

	private fun serve(on: ActivityController<ConnectorConversationActivity>, uri: Uri) {
		`when`(harness.provider.getType(uri))
			.thenReturn(if (uri == harness.image) "image/png" else "text/plain")
		shadowOf(on.get().contentResolver).registerInputStream(uri, byteArrayOf(1).inputStream())
	}

	private fun drop(
		on: ActivityController<ConnectorConversationActivity>,
		clip: ClipData,
		target: Int = android.R.id.content,
		granted: Boolean = true,
	): Boolean {
		val view = on.get().findViewById<View>(target)
		// The system announces a drag first; view groups only take drops after that.
		view.dispatchDragEvent(dragEvent(DragEvent.ACTION_DRAG_STARTED, clip))
		val event = dragEvent(DragEvent.ACTION_DROP, clip)
		if (granted) ReflectionHelpers.setField(event, "mDragAndDropPermissions", permission)
		val handled = view.dispatchDragEvent(event)
		ShadowLooper.idleMainLooper()
		return handled
	}

	private fun dragEvent(action: Int, clip: ClipData) =
		ReflectionHelpers.callConstructor(DragEvent::class.java).also {
			ReflectionHelpers.setField(it, "mAction", action)
			ReflectionHelpers.setField(it, "mClipData", clip)
			ReflectionHelpers.setField(it, "mClipDescription", clip.description)
		}
}
