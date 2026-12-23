package org.briarproject.briar.android.connector

import android.app.Application
import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = Application::class)
class ConnectorReplyTargetTest {
	private val item = ConnectorConversationMessageItem(
		ConnectorSources.TELEGRAM,
		"thread",
		"message",
		1,
		false,
		"text",
		ConnectorMessageType.TEXT,
	)
	private fun preview(row: ConnectorConversationMessageItem) =
		ConnectorReplyTarget.from(row, RuntimeEnvironment.getApplication().resources).preview

	@Test fun telegramPhotoCaptionIsCollapsedAndBoundedByCodePoint() {
		val photo = item.copy(type = ConnectorMessageType.PHOTO, text = "  hello\n  world  ")
		assertEquals("Photo • hello world", preview(photo))
		assertEquals("Photo • " + "😀".repeat(72) + "…", preview(photo.copy(text = "😀".repeat(80))))
	}

	@Test fun captionlessTelegramAndMatrixPhotosUsePhotoLabel() {
		val photo = item.copy(type = ConnectorMessageType.PHOTO)
		assertEquals("Photo", preview(photo.copy(text = "")))
		assertEquals("Photo", preview(photo.copy(text = " \n ")))
		assertEquals("Photo", preview(photo.copy(connectorSource = ConnectorSources.MATRIX)))
	}

	@Test fun audioAndFileFallbacksPreserveSanitizedNames() {
		val file = item.copy(type = ConnectorMessageType.FILE)
		for (name in listOf(null, "  ", "\u200b")) {
			assertEquals(
				"Audio",
				preview(file.copy(attachment = ConnectorAttachmentMetadata(name, isAudio = true))),
			)
		}
		assertEquals(
			"song.mp3",
			preview(file.copy(attachment = ConnectorAttachmentMetadata("/path/song.mp3", isAudio = true))),
		)
		assertEquals("File", preview(file.copy(attachment = ConnectorAttachmentMetadata(" "))))
	}

	@Test fun matrixVideoFallbackPreservesNamesAndOtherFileLabels() {
		val file = item.copy(
			connectorSource = ConnectorSources.MATRIX,
			type = ConnectorMessageType.FILE,
		)
		fun attached(name: String?, mimeType: String, isAudio: Boolean = false) = preview(
			file.copy(
				attachment = ConnectorAttachmentMetadata(name, mimeType = mimeType, isAudio = isAudio),
			),
		)
		assertEquals("Video", attached(null, "video/mp4"))
		assertEquals("clip.mp4", attached("/path/clip.mp4", "video/mp4"))
		assertEquals("Audio", attached(null, "audio/ogg", isAudio = true))
		assertEquals("File", attached(null, "application/pdf"))
	}

	@Test fun textUndecryptableAndReplyEligibilityRemainUnchanged() {
		assertEquals("some text", preview(item.copy(text = " some\ntext ")))
		assertEquals(
			"Unable to decrypt this message. Encryption keys are unavailable.",
			preview(item.copy(type = ConnectorMessageType.UNDECRYPTABLE)),
		)
		assertTrue(ConnectorReplyTarget.canReplyTo(item))
		assertFalse(ConnectorReplyTarget.canReplyTo(item.copy(connectorMessageId = " ")))
		assertFalse(ConnectorReplyTarget.canReplyTo(item.copy(type = ConnectorMessageType.DELETED)))
		assertFalse(
			ConnectorReplyTarget.canReplyTo(item.copy(localEchoStatus = ConnectorLocalEchoStatus.PENDING)),
		)
	}
}
