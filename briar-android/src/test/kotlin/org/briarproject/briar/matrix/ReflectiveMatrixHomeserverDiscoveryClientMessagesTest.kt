package org.briarproject.briar.matrix

import org.briarproject.briar.api.connector.ConnectorAttachmentMetadata
import org.briarproject.briar.api.connector.ConnectorMessageReceiptState
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorReactionSummary
import org.briarproject.briar.api.matrix.MatrixAuthSession.RecoverableErrorDetail.NONE
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.FakeTimelineEventSpec
import org.matrix.rustcomponents.sdk.FileInfo
import org.matrix.rustcomponents.sdk.FileMessageContent
import org.matrix.rustcomponents.sdk.ImageInfo
import org.matrix.rustcomponents.sdk.ImageMessageContent
import org.matrix.rustcomponents.sdk.MediaSource
import org.matrix.rustcomponents.sdk.Mentions
import org.matrix.rustcomponents.sdk.MessageType
import org.matrix.rustcomponents.sdk.ProfileDetails
import org.matrix.rustcomponents.sdk.Reaction
import org.matrix.rustcomponents.sdk.ReactionSenderData
import org.matrix.rustcomponents.sdk.Receipt
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import java.util.concurrent.TimeUnit

class ReflectiveMatrixHomeserverDiscoveryClientMessagesTest {

	@Test
	fun `undecryptable event survives and retry preserves row identity without duplicates`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					TimelineItem(
						FakeTimelineEventSpec(
							EventOrTransactionId.EventId("\$encrypted"),
							"@bob:example.org",
							null,
							1_000uL,
							decryptionSessionId = "session-key-id",
						),
					),
				),
			),
		)
		val placeholder = client.getRecentMessages("!room:example.org", 1)!!.single()
		assertEquals(ConnectorMessageType.UNDECRYPTABLE, placeholder.type)
		assertEquals("session-key-id", placeholder.decryptionSessionId)
		val row = org.briarproject.briar.android.connector.ConnectorConversationMessageItem
		val message = org.briarproject.briar.api.connector.ConnectorMessage(
			org.briarproject.briar.api.connector.ConnectorSources.MATRIX,
			"!room:example.org",
			placeholder.eventId,
			1,
			false,
			"",
			1,
			placeholder.type,
		)
		assertEquals(1, row.fromMessages(listOf(message)).size)
		val subscription = client.observeRoom("!room:example.org") {}!!
		val conversation = client.observeRoom("!room:example.org") {}!!
		assertFalse(client.retryDecryption("!other:example.org", "session-key-id"))
		assertTrue(client.retryDecryption("!room:example.org", "session-key-id"))
		assertEquals(2, FakeMatrixSdkState.decryptionRetryCount)
		val decrypted = client.getRecentMessages("!room:example.org", 1)!!.single()
		assertEquals(placeholder.eventId, decrypted.eventId)
		assertEquals("session-key-id", decrypted.bodyText)
		val rows = row.fromMessages(
			listOf(
				message,
				message.copy(
					text = decrypted.bodyText,
					type = decrypted.type,
				),
			),
		)
		assertEquals(1, rows.size)
		assertEquals(decrypted.bodyText, rows.single().text)
		subscription.cancel()
		conversation.cancel()
		assertFalse(client.retryDecryption("!room:example.org", "session-key-id"))
	}

	@After
	fun tearDown() {
		FakeMatrixSdkState.reset()
	}

	@Test
	fun `structured mentions identify only the signed-in user`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val mentions = listOf(
			Mentions(listOf("@alice:matrix.example.org")),
			Mentions(listOf("@other:example.org")),
			null,
		)
		val events = mentions.mapIndexed { index, mention ->
			TimelineItem(
				FakeTimelineEventSpec(
					EventOrTransactionId.EventId("\$event$index"),
					"@bob:example.org",
					"hello",
					(index + 1).toULong(),
					mentions = mention,
				),
			)
		}
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(TimelineDiff.Reset(events))
		assertEquals(
			listOf(true, false, false),
			client.getRecentMessages("!room:example.org", 10)!!.map { it.isHighlighted },
		)
	}

	@Test
	fun `getRecentMessages distinguishes missing session and room from an empty snapshot`() {
		val client = ReflectiveMatrixHomeserverDiscoveryClient()

		assertEquals(emptyList<Any>(), client.getRecentMessages("!missing:example.org", 0))
		assertNull(client.getRecentMessages("!missing:example.org", 20))
		assertEquals(NONE, client.login("https://matrix.example.org", "alice", "swordfish"))
		assertNull(client.getRecentMessages("!missing:example.org", 20))
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		assertEquals(emptyList<Any>(), client.getRecentMessages("!room:example.org", 0))
		assertEquals(0, FakeMatrixSdkState.timelineCallCount)
		assertEquals(0, FakeMatrixSdkState.roomCloseCount)
	}

	@Test
	fun `redacted events remain between surrounding messages with identity and direction intact`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val deleted = TimelineItem(
			FakeTimelineEventSpec(
				EventOrTransactionId.EventId("\$deleted:example.org"),
				"@bob:example.org",
				null,
				2_000uL,
				own = true,
				redacted = true,
			),
		)
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$before:example.org", "before", 1_000uL),
					deleted,
					remoteEvent("\$after:example.org", "after", 3_000uL),
				),
			),
		)

		assertEquals(
			listOf(
				MatrixMessageSnapshot("\$before:example.org", "@alice:example.org", "before", 1L, false),
				MatrixMessageSnapshot(
					"\$deleted:example.org",
					"@bob:example.org",
					"",
					2L,
					true,
					type = ConnectorMessageType.DELETED,
				),
				MatrixMessageSnapshot("\$after:example.org", "@alice:example.org", "after", 3L, false),
			),
			client.getRecentMessages("!room:example.org", 3),
		)
		assertEquals(3, FakeMatrixSdkState.eventTimelineItemDestroyCount)
		assertEquals(2, FakeMatrixSdkState.messageContentDestroyCount)
	}

	@Test
	fun `getRecentMessages maps Matrix images to connector photo placeholders`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$image:example.org",
						"private image body",
						2_000uL,
						messageType = MessageType.Image,
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 1)

		assertEquals(ConnectorMessageType.PHOTO, result?.single()?.type)
		assertEquals(1, FakeMatrixSdkState.messageContentDestroyCount)
		assertEquals(1, FakeMatrixSdkState.eventTimelineItemDestroyCount)
	}

	@Test
	fun `getRecentMessages preserves Matrix Image attachment uri`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$photo:example.org",
						"image.jpg",
						2_000uL,
						messageType = MessageType.Image(
							ImageMessageContent(
								filename = "image.jpg",
								source = MediaSource("mxc://example.org/img123"),
							),
						),
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 1)

		assertEquals(ConnectorMessageType.PHOTO, result?.single()?.type)
		assertEquals("mxc://example.org/img123", result?.single()?.attachment?.uri)
	}

	@Test
	fun `getMediaThumbnail returns SDK bytes when available`() {
		val client = loggedInClient()
		val expected = byteArrayOf(1, 2, 3, 4)
		FakeMatrixSdkState.mediaThumbnailToReturn = expected

		val result = client.getMediaThumbnail("mxc://example.org/test", 240, 240)

		assertArrayEquals(expected, result)
		assertEquals(1, FakeMatrixSdkState.getMediaThumbnailCallCount)
		assertEquals("mxc://example.org/test", FakeMatrixSdkState.lastMediaThumbnailSource?.url())
		assertEquals(240uL, FakeMatrixSdkState.lastMediaThumbnailWidth)
		assertEquals(240uL, FakeMatrixSdkState.lastMediaThumbnailHeight)
		assertEquals(1, FakeMatrixSdkState.mediaSourceDestroyCount)
	}

	@Test
	fun `getMediaThumbnail returns null when SDK throws`() {
		val client = loggedInClient()
		FakeMatrixSdkState.mediaThumbnailFailureToThrow = RuntimeException("boom")

		val result = client.getMediaThumbnail("mxc://example.org/test", 240, 240)

		assertNull(result)
		assertEquals(1, FakeMatrixSdkState.mediaSourceDestroyCount)
	}

	@Test
	fun `getMediaThumbnail returns null when logged out`() {
		val client = loggedInClient()
		client.logout()

		val result = client.getMediaThumbnail("mxc://example.org/test", 240, 240)

		assertNull(result)
		assertEquals(0, FakeMatrixSdkState.getMediaThumbnailCallCount)
	}

	@Test
	fun `getMediaThumbnail returns null when logout occurs during fetch`() {
		val client = loggedInClient()
		FakeMatrixSdkState.mediaThumbnailToReturn = byteArrayOf(1, 2)
		FakeMatrixSdkState.onGetMediaThumbnail = {
			client.logout()
		}

		val result = client.getMediaThumbnail("mxc://example.org/test", 240, 240)

		assertNull(result)
		assertEquals(1, FakeMatrixSdkState.getMediaThumbnailCallCount)
	}

	@Test
	fun `getMediaThumbnail skips encrypted original without thumbnail source`() {
		val client = loggedInClient()
		FakeMatrixSdkState.mediaThumbnailToReturn = byteArrayOf(9, 8, 7)
		val attachment = ConnectorAttachmentMetadata(
			uri = "mxc://example.org/encrypted_img",
			mediaSourceJson = "{\"url\":\"mxc://example.org/encrypted_img\",\"key\":\"k\"}",
		)

		val result = client.getMediaThumbnail(attachment, 240, 240)

		assertNull(result)
		assertEquals(0, FakeMatrixSdkState.getMediaThumbnailCallCount)
	}

	@Test
	fun `getMediaThumbnail uses plain mediaSourceJson when no thumbnail source`() {
		val client = loggedInClient()
		val expected = byteArrayOf(4, 3, 2)
		FakeMatrixSdkState.mediaThumbnailToReturn = expected
		val attachment = ConnectorAttachmentMetadata(
			uri = "mxc://example.org/plain_img",
			mediaSourceJson = "{\"url\":\"mxc://example.org/plain_img\"}",
		)

		val result = client.getMediaThumbnail(attachment, 240, 240)

		assertArrayEquals(expected, result)
		assertEquals(
			"{\"url\":\"mxc://example.org/plain_img\"}",
			FakeMatrixSdkState.lastMediaThumbnailSource?.toJson(),
		)
	}

	@Test
	fun `getMediaThumbnail uses encrypted thumbnail source when present`() {
		val client = loggedInClient()
		val expected = byteArrayOf(1, 1, 2)
		FakeMatrixSdkState.mediaThumbnailToReturn = expected
		val thumbJson = "{\"url\":\"mxc://example.org/enc_thumb\",\"key\":\"k\"}"
		val attachment = ConnectorAttachmentMetadata(
			uri = "mxc://example.org/enc_orig",
			mediaSourceJson = "{\"url\":\"mxc://example.org/enc_orig\",\"key\":\"k\"}",
			thumbnailSourceJson = thumbJson,
		)

		val result = client.getMediaThumbnail(attachment, 240, 240)

		assertArrayEquals(expected, result)
		assertEquals(thumbJson, FakeMatrixSdkState.lastMediaThumbnailSource?.toJson())
	}

	@Test
	fun `getMediaThumbnail prefers thumbnailSourceJson from attachment when present`() {
		val client = loggedInClient()
		val expected = byteArrayOf(5, 6, 7)
		FakeMatrixSdkState.mediaThumbnailToReturn = expected
		val attachment = ConnectorAttachmentMetadata(
			uri = "mxc://example.org/orig_img",
			mediaSourceJson = "{\"url\":\"mxc://example.org/orig_img\"}",
			thumbnailUri = "mxc://example.org/thumb_img",
			thumbnailSourceJson = "{\"url\":\"mxc://example.org/thumb_img\"}",
		)

		val result = client.getMediaThumbnail(attachment, 240, 240)

		assertArrayEquals(expected, result)
		assertEquals(
			"{\"url\":\"mxc://example.org/thumb_img\"}",
			FakeMatrixSdkState.lastMediaThumbnailSource?.toJson(),
		)
	}

	@Test
	fun `getRecentMessages maps Matrix file attachment metadata`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val fileContent = FileMessageContent(
			filename = "contract.pdf",
			info = FileInfo(
				mimetype = "application/pdf",
				size = 5000uL,
				thumbnailInfo = null,
				thumbnailSource = null,
			),
		)
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$file:example.org",
						"contract.pdf",
						2_000uL,
						messageType = MessageType.File(fileContent),
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 1)
		val msg = result?.single()

		assertEquals(ConnectorMessageType.FILE, msg?.type)
		assertEquals("contract.pdf", msg?.attachment?.fileName)
		assertEquals("application/pdf", msg?.attachment?.mimeType)
		assertEquals(5000L, msg?.attachment?.size)
		assertEquals(1, FakeMatrixSdkState.messageContentDestroyCount)
		assertEquals(1, FakeMatrixSdkState.eventTimelineItemDestroyCount)
	}

	@Test
	fun `getRecentMessages maps video metadata and duration`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val info = org.matrix.rustcomponents.sdk.VideoInfo(
			java.time.Duration.ofMillis(42_000),
			"video/mp4",
			5000uL,
		)
		val content = org.matrix.rustcomponents.sdk.VideoMessageContent("clip.mp4", info)
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$video:example.org",
						"clip",
						2_000uL,
						messageType = MessageType.Video(content),
					),
				),
			),
		)
		val message = client.getRecentMessages("!room:example.org", 1)?.single()
		assertEquals(ConnectorMessageType.FILE, message?.type)
		assertEquals(false, message?.isAudio)
		assertEquals("video/mp4", message?.attachment?.mimeType)
		assertEquals("clip.mp4", message?.attachment?.fileName)
		assertEquals(42_000L, message?.attachment?.durationMillis)
	}

	@Test
	fun `getRecentMessages maps audio duration`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val info = org.matrix.rustcomponents.sdk.AudioInfo(
			java.time.Duration.ofMillis(42_000),
			"audio/ogg",
			5000uL,
		)
		val content = org.matrix.rustcomponents.sdk.AudioMessageContent("voice.ogg", info)
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$audio:example.org",
						"voice",
						2_000uL,
						messageType = MessageType.Audio(content),
					),
				),
			),
		)
		val message = client.getRecentMessages("!room:example.org", 1)?.single()
		assertEquals(ConnectorMessageType.FILE, message?.type)
		assertEquals(true, message?.attachment?.isAudio)
		assertEquals(true, message?.isAudio)
		assertEquals(42_000L, message?.attachment?.durationMillis)
	}

	@Test
	fun `getRecentMessages falls back to voice note audio details and avoids java-time reference`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val voiceContent = org.matrix.rustcomponents.sdk.AudioMessageContent(
			filename = "voice-note.ogg",
			info = null,
			audio = org.matrix.rustcomponents.sdk.UnstableAudioDetailsContent(
				java.time.Duration.ofMillis(17_500),
			),
		)
		val overflowContent = org.matrix.rustcomponents.sdk.AudioMessageContent(
			filename = "overflow.ogg",
			info = org.matrix.rustcomponents.sdk.AudioInfo(
				java.time.Duration.ofSeconds(Long.MAX_VALUE),
				"audio/ogg",
				null,
			),
		)
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$voice:example.org",
						"voice",
						2_000uL,
						messageType = MessageType.Audio(voiceContent),
					),
					remoteEvent(
						"\$overflow:example.org",
						"overflow",
						3_000uL,
						messageType = MessageType.Audio(overflowContent),
					),
				),
			),
		)
		val messages = client.getRecentMessages("!room:example.org", 2).orEmpty()
		assertEquals(2, messages.size)
		assertEquals(true, messages[0].attachment?.isAudio)
		assertEquals(17_500L, messages[0].attachment?.durationMillis)
		assertEquals(true, messages[1].attachment?.isAudio)
		assertNull(messages[1].attachment?.durationMillis)

		val classBytes = ReflectiveMatrixHomeserverDiscoveryClient::class.java
			.getResourceAsStream("ReflectiveMatrixHomeserverDiscoveryClient.class")!!
			.use { it.readBytes() }
		assertFalse(
			"must not reference java/time/Duration (Android API 26+) on minSdk 21",
			String(classBytes, Charsets.ISO_8859_1).contains("java/time/Duration"),
		)
	}

	@Test
	fun `getRecentMessages maps Matrix image attachment metadata`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val imageContent = ImageMessageContent(
			filename = "photo.jpg",
			info = ImageInfo(
				height = null,
				width = null,
				mimetype = "image/jpeg",
				size = 12345uL,
				thumbnailInfo = null,
				thumbnailSource = null,
				blurhash = null,
				isAnimated = null,
			),
		)
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$img:example.org",
						"photo.jpg",
						2_000uL,
						messageType = MessageType.Image(imageContent),
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 1)
		val msg = result?.single()

		assertEquals(ConnectorMessageType.PHOTO, msg?.type)
		assertEquals("photo.jpg", msg?.attachment?.fileName)
		assertEquals("image/jpeg", msg?.attachment?.mimeType)
		assertEquals(12345L, msg?.attachment?.size)
	}

	@Test
	fun `getRecentMessages handles null attachment info without failing`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val fileContentNoInfo = FileMessageContent(
			filename = "unknown.bin",
			info = null,
		)
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$file:example.org",
						"unknown.bin",
						2_000uL,
						messageType = MessageType.File(fileContentNoInfo),
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 1)
		val msg = result?.single()

		assertEquals(ConnectorMessageType.FILE, msg?.type)
		assertEquals("unknown.bin", msg?.attachment?.fileName)
		assertNull(msg?.attachment?.mimeType)
		assertNull(msg?.attachment?.size)
	}

	@Test
	fun `getRecentMessages preserves Matrix edited state`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$edited:example.org", "edited body", 2_000uL, edited = true),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 1)

		assertTrue(result?.single()?.isEdited == true)
	}

	@Test
	fun `getRecentMessages preserves Matrix reply state and destroys the reply handle`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$reply:example.org", "reply body", 2_000uL, isReply = true),
					remoteEvent("\$plain:example.org", "plain body", 3_000uL),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 2)

		assertEquals(listOf(true, false), result?.map { it.isReply })
		assertEquals("\$original:example.org", result?.first()?.replyReference?.eventId)
		assertEquals("original", result?.first()?.replyReference?.preview)
		assertEquals(null, result?.last()?.replyReference)
		assertEquals(1, FakeMatrixSdkState.inReplyToDetailsDestroyCount)
	}

	@Test
	fun `unavailable reply retains target without original text`() {
		val client = loggedInClient()
		FakeMatrixSdkState.replyUnavailable = true
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(remoteEvent("\$reply:example.org", "answer", 2_000uL, isReply = true)),
			),
		)
		val reference = client.getRecentMessages("!room:example.org", 1)?.single()?.replyReference
		assertEquals("\$original:example.org", reference?.eventId)
		assertEquals(null, reference?.preview)
	}

	@Test
	fun `getRecentMessages maps only non-empty reactions to aggregate counts`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$reacted:example.org",
						"body",
						2_000uL,
						reactions = listOf(
							Reaction("👍", List(2) { ReactionSenderData() }),
							Reaction("", listOf(ReactionSenderData())),
							Reaction("😂", emptyList()),
						),
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 1)

		assertEquals(listOf(ConnectorReactionSummary("👍", 2)), result?.single()?.reactions)
	}

	@Test
	fun `getRecentMessages caps reaction sender IDs while preserving the full count`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$reacted:example.org",
						"body",
						2_000uL,
						reactions = listOf(
							Reaction("👍", List(60) { ReactionSenderData("@user$it:example.org") }),
							Reaction("", listOf(ReactionSenderData())),
							Reaction("😂", emptyList()),
						),
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 1)

		val reaction = result!!.single().reactions.single()
		assertEquals(60, reaction.count)
		assertEquals(50, reaction.senderIds.size)
		assertEquals("@user0:example.org", reaction.senderIds.first())
		assertEquals("@user49:example.org", reaction.senderIds.last())
	}

	@Test
	fun `getRecentMessages maps video, audio, file, gallery to FILE placeholders`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$video:example.org",
						"private video body",
						2_000uL,
						messageType = MessageType.Video,
					),
					remoteEvent(
						"\$audio:example.org",
						"private audio body",
						3_000uL,
						messageType = MessageType.Audio,
					),
					remoteEvent(
						"\$file:example.org",
						"private file body",
						4_000uL,
						messageType = MessageType.File,
					),
					remoteEvent(
						"\$gallery:example.org",
						"private gallery body",
						5_000uL,
						messageType = MessageType.Gallery,
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 4)

		assertEquals(
			listOf(
				ConnectorMessageType.FILE,
				ConnectorMessageType.FILE,
				ConnectorMessageType.FILE,
				ConnectorMessageType.FILE,
			),
			result?.map { it.type },
		)
	}

	@Test
	fun `getRecentMessages maps Location, Notice, Emote, and Other to connector text`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$location:example.org",
						"private location body",
						6_000uL,
						messageType = MessageType.Location,
					),
					remoteEvent(
						"\$notice:example.org",
						"private notice body",
						7_000uL,
						messageType = MessageType.Notice,
					),
					remoteEvent(
						"\$emote:example.org",
						"private emote body",
						8_000uL,
						messageType = MessageType.Emote,
					),
					remoteEvent(
						"\$other:example.org",
						"private other body",
						9_000uL,
						messageType = MessageType.Other,
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 4)

		assertEquals(
			List(4) { ConnectorMessageType.TEXT },
			result?.map { it.type },
		)
		assertEquals(listOf(false, true, false, false), result?.map { it.isNotice })
		assertEquals(listOf(false, false, true, false), result?.map { it.isEmote })
	}

	@Test
	fun `getRecentMessages preserves edited and reply flags independently of message type`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$file:example.org",
						"private file body",
						2_000uL,
						messageType = MessageType.File,
						edited = true,
						isReply = true,
					),
					remoteEvent(
						"\$image:example.org",
						"private image body",
						3_000uL,
						messageType = MessageType.Image,
						edited = true,
					),
					remoteEvent(
						"\$notice:example.org",
						"private notice body",
						4_000uL,
						messageType = MessageType.Notice,
						isReply = true,
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 3)

		assertEquals(
			listOf(ConnectorMessageType.FILE, ConnectorMessageType.PHOTO, ConnectorMessageType.TEXT),
			result?.map { it.type },
		)
		assertEquals(listOf(true, true, false), result?.map { it.isEdited })
		assertEquals(listOf(true, false, true), result?.map { it.isReply })
		assertEquals(2, FakeMatrixSdkState.inReplyToDetailsDestroyCount)
	}

	@Test
	fun `getRecentMessages applies every diff and maps bounded remote text events`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineSuspendAsynchronously = true
		FakeMatrixSdkState.timelineDelayMs = 10L
		FakeMatrixSdkState.listenerRegistrationSuspendAsynchronously = true
		FakeMatrixSdkState.listenerRegistrationDelayMs = 10L
		FakeMatrixSdkState.timelineUpdateDelayMs = 10L
		FakeMatrixSdkState.timelineDiffsToReturn = allDiffVariants()

		val result = client.getRecentMessages("!room:example.org", 2)

		assertEquals(
			listOf(
				MatrixMessageSnapshot("\$a:example.org", "@alice:example.org", "older", 3L, false),
				MatrixMessageSnapshot(
					"\$b:example.org",
					"@bob:example.org",
					"newer",
					18_446_744_073_709_551L,
					true,
				),
			),
			result,
		)
		assertEquals(1, FakeMatrixSdkState.timelineCallCount)
		assertEquals(1, FakeMatrixSdkState.listenerAddCount)
		assertEquals(0, FakeMatrixSdkState.paginationCallCount)
		assertEquals(listOf("listener"), FakeMatrixSdkState.timelineOperationOrder)
		assertEquals(1, FakeMatrixSdkState.roomCloseCount)
		assertEquals(1, FakeMatrixSdkState.timelineCloseCount)
		assertEquals(1, FakeMatrixSdkState.taskCancelCount)
		assertEquals(1, FakeMatrixSdkState.taskCloseCount)
		assertEquals(11, FakeMatrixSdkState.timelineDiffDestroyCount)
		assertEquals(10, FakeMatrixSdkState.timelineItemCloseCount)
		assertEquals(4, FakeMatrixSdkState.eventTimelineItemDestroyCount)
		assertEquals(3, FakeMatrixSdkState.messageContentDestroyCount)
		assertEquals(1, FakeMatrixSdkState.otherContentDestroyCount)
	}

	@Test
	fun `getRecentMessages paginates once then maps a fresh full snapshot`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(listOf(remoteEvent("\$newer:example.org", "newer", 2_000uL))),
		)
		FakeMatrixSdkState.timelineDiffsAfterPagination = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$older:example.org", "older", 1_000uL),
					remoteEvent("\$newer:example.org", "newer", 2_000uL),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 2)

		assertEquals(
			listOf(
				MatrixMessageSnapshot("\$older:example.org", "@alice:example.org", "older", 1L, false),
				MatrixMessageSnapshot("\$newer:example.org", "@alice:example.org", "newer", 2L, false),
			),
			result,
		)
		assertEquals(1, FakeMatrixSdkState.paginationCallCount)
		assertEquals(listOf(1), FakeMatrixSdkState.paginationRequestedEventCounts)
		assertEquals(
			listOf("listener", "paginateBackwards", "listener"),
			FakeMatrixSdkState.timelineOperationOrder,
		)
		assertEquals(2, FakeMatrixSdkState.listenerAddCount)
		assertEquals(2, FakeMatrixSdkState.taskCancelCount)
		assertEquals(2, FakeMatrixSdkState.taskCloseCount)
		assertEquals(1, FakeMatrixSdkState.timelineCloseCount)
		assertEquals(1, FakeMatrixSdkState.roomCloseCount)
		assertEquals(2, FakeMatrixSdkState.timelineDiffDestroyCount)
		assertEquals(3, FakeMatrixSdkState.timelineItemCloseCount)
		assertEquals(3, FakeMatrixSdkState.eventTimelineItemDestroyCount)
		assertEquals(3, FakeMatrixSdkState.messageContentDestroyCount)
	}

	@Test
	fun `older page reports messages and end of history from one request`() {
		for (reachedStart in listOf(false, true)) {
			FakeMatrixSdkState.reset()
			val client = loggedInClient()
			FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
			FakeMatrixSdkState.timelineDiffsToReturn = listOf(
				TimelineDiff.Reset(listOf(remoteEvent("\$new:example.org", "new", 2_000uL))),
			)
			FakeMatrixSdkState.timelineDiffsAfterPagination = listOf(
				TimelineDiff.Reset(
					listOf(
						remoteEvent("\$old:example.org", "old", 1_000uL),
						remoteEvent("\$new:example.org", "new", 2_000uL),
					),
				),
			)
			FakeMatrixSdkState.paginationHitTimelineStart = reachedStart

			val page = client.loadOlderMessages("!room:example.org", "\$new:example.org", 10)!!

			assertEquals(listOf("\$old:example.org"), page.messages.map { it.eventId })
			assertEquals(reachedStart, page.reachedStart)
			assertEquals(1, FakeMatrixSdkState.paginationCallCount)
			assertEquals(listOf(10), FakeMatrixSdkState.paginationRequestedEventCounts)
			assertEquals(2, FakeMatrixSdkState.taskCloseCount)
			assertEquals(1, FakeMatrixSdkState.timelineCloseCount)
			assertEquals(1, FakeMatrixSdkState.roomCloseCount)
		}
	}

	@Test
	fun `older page includes cached history before anchor and excludes live tail`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$cached:example.org", "cached", 2_000uL),
					remoteEvent("\$anchor:example.org", "anchor", 3_000uL),
				),
			),
		)
		FakeMatrixSdkState.timelineDiffsAfterPagination = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$old:example.org", "old", 1_000uL),
					remoteEvent("\$cached:example.org", "cached", 2_000uL),
					remoteEvent("\$anchor:example.org", "anchor", 3_000uL),
					remoteEvent("\$live:example.org", "live", 4_000uL),
				),
			),
		)
		FakeMatrixSdkState.paginationHitTimelineStart = true

		val page = client.loadOlderMessages("!room:example.org", "\$anchor:example.org", 1)!!

		assertEquals(listOf("\$cached:example.org"), page.messages.map { it.eventId })
		assertEquals(false, page.reachedStart)
		assertEquals(1, FakeMatrixSdkState.paginationCallCount)
	}

	@Test
	fun `older page recovers anchor from a shrunk timeline`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val newest = remoteEvent("\$new", "new", 4_000uL)
		val anchor = remoteEvent("\$anchor", "anchor", 3_000uL)
		val old = remoteEvent("\$old", "old", 2_000uL)
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(TimelineDiff.Reset(listOf(newest)))
		FakeMatrixSdkState.timelinePaginationSnapshots.addAll(
			listOf(
				listOf(TimelineDiff.Reset(listOf(newest))),
				listOf(TimelineDiff.Reset(listOf(anchor, newest))),
				listOf(TimelineDiff.Reset(listOf(old, anchor, newest))),
			),
		)

		val page = client.loadOlderMessages("!room:example.org", "\$anchor", 1)!!

		assertEquals(listOf("\$old"), page.messages.map { it.eventId })
		assertEquals(false, page.reachedStart)
		assertEquals(3, FakeMatrixSdkState.paginationCallCount)
		assertEquals(1, FakeMatrixSdkState.timelineCloseCount)
		assertEquals(1, FakeMatrixSdkState.roomCloseCount)
	}

	@Test
	fun `older page stops at timeline start when anchor is missing`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.paginationHitTimelineStart = true

		assertEquals(null, client.loadOlderMessages("!room:example.org", "\$missing", 10))
		assertEquals(1, FakeMatrixSdkState.paginationCallCount)
		assertEquals(1, FakeMatrixSdkState.timelineCloseCount)
	}

	@Test
	fun `older page fails when anchor is absent`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(listOf(remoteEvent("\$new:example.org", "new", 2_000uL))),
		)

		assertEquals(null, client.loadOlderMessages("!room:example.org", "\$missing", 10))
		assertEquals(10, FakeMatrixSdkState.paginationCallCount)
		assertEquals(1, FakeMatrixSdkState.timelineCloseCount)
		assertEquals(1, FakeMatrixSdkState.roomCloseCount)
	}

	@Test
	fun `older page failure does not return the initial snapshot and expires unauthorized session`() {
		for (unauthorized in listOf(false, true)) {
			FakeMatrixSdkState.reset()
			val client = loggedInClient()
			var expired = false
			client.setOnSessionExpiredListener { expired = true }
			FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
			FakeMatrixSdkState.timelineDiffsToReturn = listOf(
				TimelineDiff.Reset(listOf(remoteEvent("\$new:example.org", "new", 2_000uL))),
			)
			FakeMatrixSdkState.paginationFailureToThrow = IllegalStateException(
				if (unauthorized) "M_UNKNOWN_TOKEN" else "failed",
			)

			assertEquals(null, client.loadOlderMessages("!room:example.org", "\$new:example.org", 10))
			assertEquals(unauthorized, expired)
			assertEquals(1, FakeMatrixSdkState.paginationCallCount)
			assertEquals(1, FakeMatrixSdkState.taskCloseCount)
			assertEquals(1, FakeMatrixSdkState.timelineCloseCount)
			assertEquals(1, FakeMatrixSdkState.roomCloseCount)
		}
	}

	@Test
	fun `getRecentMessages deduplicates overlapping timeline events across pagination`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$event2:example.org", "message 2", 2_000uL),
					remoteEvent("\$event3:example.org", "message 3", 3_000uL),
				),
			),
		)
		FakeMatrixSdkState.timelineDiffsAfterPagination = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$event1:example.org", "message 1", 1_000uL),
					remoteEvent("\$event2:example.org", "message 2 (updated)", 2_000uL),
					remoteEvent("\$event2:example.org", "message 2 (updated)", 2_000uL),
					remoteEvent("\$event3:example.org", "message 3", 3_000uL),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 3)

		assertEquals(
			listOf(
				MatrixMessageSnapshot("\$event1:example.org", "@alice:example.org", "message 1", 1L, false),
				MatrixMessageSnapshot(
					"\$event2:example.org",
					"@alice:example.org",
					"message 2 (updated)",
					2L,
					false,
				),
				MatrixMessageSnapshot(
					"\$event3:example.org",
					"@alice:example.org",
					"message 3",
					3L,
					false,
				),
			),
			result,
		)
	}

	@Test
	fun `getRecentMessages preserves edited state across pagination duplicates`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$event2:example.org",
						"message 2 (edited)",
						2_000uL,
						edited = true,
					),
					remoteEvent("\$event3:example.org", "message 3", 3_000uL),
				),
			),
		)
		FakeMatrixSdkState.timelineDiffsAfterPagination = listOf(
			TimelineDiff.Reset(
				listOf(
					// Unedited followed by edited
					remoteEvent(
						"\$event1:example.org",
						"message 1 (original)",
						1_000uL,
						edited = false,
					),
					remoteEvent(
						"\$event1:example.org",
						"message 1 (edited)",
						1_000uL,
						edited = true,
					),
					// Edited followed by unedited stale original
					remoteEvent(
						"\$event2:example.org",
						"message 2 (edited)",
						2_000uL,
						edited = true,
					),
					remoteEvent(
						"\$event2:example.org",
						"message 2 (original)",
						2_000uL,
						edited = false,
					),
					remoteEvent("\$event3:example.org", "message 3", 3_000uL),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 3)

		assertEquals(
			listOf(
				MatrixMessageSnapshot(
					"\$event1:example.org",
					"@alice:example.org",
					"message 1 (edited)",
					1L,
					false,
					isEdited = true,
				),
				MatrixMessageSnapshot(
					"\$event2:example.org",
					"@alice:example.org",
					"message 2 (edited)",
					2L,
					false,
					isEdited = true,
				),
				MatrixMessageSnapshot(
					"\$event3:example.org",
					"@alice:example.org",
					"message 3",
					3L,
					false,
				),
			),
			result,
		)
	}

	@Test
	fun `getRecentMessages preserves edited state across initial snapshot duplicates`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$event1:example.org",
						"message 1 (original)",
						1_000uL,
						edited = false,
					),
					remoteEvent(
						"\$event1:example.org",
						"message 1 (edited)",
						1_000uL,
						edited = true,
					),
					remoteEvent(
						"\$event2:example.org",
						"message 2 (edited)",
						2_000uL,
						edited = true,
					),
					remoteEvent(
						"\$event2:example.org",
						"message 2 (original)",
						2_000uL,
						edited = false,
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 2)

		assertEquals(
			listOf(
				MatrixMessageSnapshot(
					"\$event1:example.org",
					"@alice:example.org",
					"message 1 (edited)",
					1L,
					false,
					isEdited = true,
				),
				MatrixMessageSnapshot(
					"\$event2:example.org",
					"@alice:example.org",
					"message 2 (edited)",
					2L,
					false,
					isEdited = true,
				),
			),
			result,
		)
	}

	@Test
	fun `getRecentMessages preserves deleted state across initial snapshot duplicates`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val deleted1 = TimelineItem(
			FakeTimelineEventSpec(
				EventOrTransactionId.EventId("\$event1:example.org"),
				"@alice:example.org",
				null,
				1_000uL,
				own = false,
				redacted = true,
			),
		)
		val deleted2 = TimelineItem(
			FakeTimelineEventSpec(
				EventOrTransactionId.EventId("\$event2:example.org"),
				"@alice:example.org",
				null,
				2_000uL,
				own = false,
				redacted = true,
			),
		)
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					// Deleted followed by text
					deleted1,
					remoteEvent("\$event1:example.org", "text 1", 1_000uL),
					// Text followed by deleted
					remoteEvent("\$event2:example.org", "text 2", 2_000uL),
					deleted2,
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 2)

		assertEquals(
			listOf(
				MatrixMessageSnapshot(
					"\$event1:example.org",
					"@alice:example.org",
					"",
					1L,
					false,
					type = ConnectorMessageType.DELETED,
				),
				MatrixMessageSnapshot(
					"\$event2:example.org",
					"@alice:example.org",
					"",
					2L,
					false,
					type = ConnectorMessageType.DELETED,
				),
			),
			result,
		)
	}

	@Test
	fun `getRecentMessages preserves deleted state across pagination duplicates`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$event2:example.org", "text 2", 2_000uL),
				),
			),
		)
		val deleted1 = TimelineItem(
			FakeTimelineEventSpec(
				EventOrTransactionId.EventId("\$event1:example.org"),
				"@alice:example.org",
				null,
				1_000uL,
				own = false,
				redacted = true,
			),
		)
		val deleted2 = TimelineItem(
			FakeTimelineEventSpec(
				EventOrTransactionId.EventId("\$event2:example.org"),
				"@alice:example.org",
				null,
				2_000uL,
				own = false,
				redacted = true,
			),
		)
		FakeMatrixSdkState.timelineDiffsAfterPagination = listOf(
			TimelineDiff.Reset(
				listOf(
					// Deleted followed by text
					deleted1,
					remoteEvent("\$event1:example.org", "text 1", 1_000uL),
					// Text followed by deleted
					remoteEvent("\$event2:example.org", "text 2", 2_000uL),
					deleted2,
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 2)

		assertEquals(
			listOf(
				MatrixMessageSnapshot(
					"\$event1:example.org",
					"@alice:example.org",
					"",
					1L,
					false,
					type = ConnectorMessageType.DELETED,
				),
				MatrixMessageSnapshot(
					"\$event2:example.org",
					"@alice:example.org",
					"",
					2L,
					false,
					type = ConnectorMessageType.DELETED,
				),
			),
			result,
		)
	}

	@Test
	fun `getRecentMessages clears reactions when duplicate later state is empty in initial`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$event1:example.org",
						"message 1",
						1_000uL,
						reactions = listOf(Reaction("👍", listOf(ReactionSenderData()))),
					),
					remoteEvent(
						"\$event1:example.org",
						"message 1",
						1_000uL,
						reactions = emptyList(),
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 1)

		assertEquals(
			listOf(
				MatrixMessageSnapshot(
					"\$event1:example.org",
					"@alice:example.org",
					"message 1",
					1L,
					false,
					reactions = emptyList(),
				),
			),
			result,
		)
	}

	@Test
	fun `getRecentMessages clears reactions when duplicate later state is empty in page`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$event1:example.org",
						"message 1",
						1_000uL,
						reactions = listOf(Reaction("👍", listOf(ReactionSenderData()))),
					),
				),
			),
		)
		FakeMatrixSdkState.timelineDiffsAfterPagination = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$event1:example.org",
						"message 1",
						1_000uL,
						reactions = emptyList(),
					),
					remoteEvent("\$event2:example.org", "message 2", 2_000uL),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 2)

		assertEquals(
			listOf(
				MatrixMessageSnapshot(
					"\$event1:example.org",
					"@alice:example.org",
					"message 1",
					1L,
					false,
					reactions = emptyList(),
				),
				MatrixMessageSnapshot(
					"\$event2:example.org",
					"@alice:example.org",
					"message 2",
					2L,
					false,
				),
			),
			result,
		)
	}

	@Test
	fun `getRecentMessages preserves edited empty reactions against stale duplicate`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$event1:example.org",
						"message 1 (edited)",
						1_000uL,
						edited = true,
						reactions = emptyList(),
					),
				),
			),
		)
		FakeMatrixSdkState.timelineDiffsAfterPagination = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$event1:example.org",
						"message 1 (stale original)",
						1_000uL,
						edited = false,
						reactions = listOf(Reaction("👍", listOf(ReactionSenderData()))),
					),
					remoteEvent(
						"\$event1:example.org",
						"message 1 (edited)",
						1_000uL,
						edited = true,
						reactions = emptyList(),
					),
				),
			),
		)

		val result = client.getRecentMessages("!room:example.org", 1)

		assertEquals(
			listOf(
				MatrixMessageSnapshot(
					"\$event1:example.org",
					"@alice:example.org",
					"message 1 (edited)",
					1L,
					false,
					isEdited = true,
					reactions = emptyList(),
				),
			),
			result,
		)
	}

	@Test
	fun `getRecentMessages clamps one pagination request to unsigned short range`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(TimelineDiff.Reset(emptyList()))
		FakeMatrixSdkState.timelineDiffsAfterPagination = listOf(TimelineDiff.Reset(emptyList()))

		assertEquals(emptyList<Any>(), client.getRecentMessages("!room:example.org", Int.MAX_VALUE))
		assertEquals(1, FakeMatrixSdkState.paginationCallCount)
		assertEquals(listOf(UShort.MAX_VALUE.toInt()), FakeMatrixSdkState.paginationRequestedEventCounts)
	}

	@Test
	fun `getRecentMessages returns null when pagination fails with an empty initial snapshot`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(TimelineDiff.Reset(emptyList()))
		FakeMatrixSdkState.paginationFailureToThrow = IllegalStateException("failed")

		assertNull(client.getRecentMessages("!room:example.org", 2))
		assertEquals(1, FakeMatrixSdkState.paginationCallCount)
	}

	@Test
	fun `getRecentMessages preserves initial snapshot when pagination refresh fails`() {
		val expected = listOf(
			MatrixMessageSnapshot("\$newer:example.org", "@alice:example.org", "newer", 2L, false),
		)
		val failures = listOf<Pair<Int, () -> Unit>>(
			1 to { FakeMatrixSdkState.paginationFailureToThrow = IllegalStateException("failed") },
			2 to { FakeMatrixSdkState.timelineDiffsAfterPagination = listOf(TimelineDiff.PopBack) },
		)
		failures.forEach { (expectedListenerCount, configureFailure) ->
			FakeMatrixSdkState.reset()
			val client = loggedInClient()
			FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
			FakeMatrixSdkState.timelineDiffsToReturn = listOf(
				TimelineDiff.Reset(listOf(remoteEvent("\$newer:example.org", "newer", 2_000uL))),
			)
			configureFailure()

			assertEquals(expected, client.getRecentMessages("!room:example.org", 2))
			assertEquals(1, FakeMatrixSdkState.paginationCallCount)
			assertEquals(expectedListenerCount, FakeMatrixSdkState.listenerAddCount)
			assertEquals(expectedListenerCount, FakeMatrixSdkState.taskCancelCount)
			assertEquals(expectedListenerCount, FakeMatrixSdkState.taskCloseCount)
			assertEquals(1, FakeMatrixSdkState.timelineCloseCount)
			assertEquals(1, FakeMatrixSdkState.roomCloseCount)
		}
	}

	@Test
	fun `getRecentMessages times out and destroys a late listener update`() {
		val client = loggedInClient(timeoutMs = 30L)
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineUpdateDelayMs = 200L
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(listOf(remoteEvent("\$late:example.org", "late", 5_000uL))),
		)

		val startedAt = System.nanoTime()
		val result = client.getRecentMessages("!room:example.org", 20)
		val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)

		assertNull(result)
		assertTrue("listener wait must stay bounded", elapsedMs < 500L)
		assertEquals(1, FakeMatrixSdkState.taskCancelCount)
		assertEquals(1, FakeMatrixSdkState.taskCloseCount)
		assertEquals(1, FakeMatrixSdkState.timelineCloseCount)
		assertEquals(1, FakeMatrixSdkState.roomCloseCount)
		awaitCondition(timeoutMs = 2_000L) {
			FakeMatrixSdkState.timelineDiffDestroyCount == 1
		}
		assertEquals(1, FakeMatrixSdkState.timelineItemCloseCount)
		assertEquals(0, FakeMatrixSdkState.eventTimelineItemDestroyCount)
	}

	@Test
	fun `peer read advances correct event indicator and missing receipt remains unknown`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))

		// Case 1: Outgoing messages with no receipts anywhere -> unknown.
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$m1:example.org", "first", 1_000uL, own = true),
					remoteEvent("\$m2:example.org", "second", 2_000uL, own = true),
				),
			),
		)
		val initial = client.getRecentMessages("!room:example.org", 10)!!
		assertEquals(2, initial.size)
		assertEquals(ConnectorMessageReceiptState.UNKNOWN, initial[0].receiptState)
		assertEquals(ConnectorMessageReceiptState.UNKNOWN, initial[1].receiptState)

		// Case 2: Peer has read receipt on the first message -> m1 is READ, m2 is UNREAD.
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$m1:example.org",
						"first",
						1_000uL,
						own = true,
						readReceipts = mapOf("@bob:example.org" to Receipt(1_000uL)),
					),
					remoteEvent("\$m2:example.org", "second", 2_000uL, own = true),
				),
			),
		)
		val withBobReadM1 = client.getRecentMessages("!room:example.org", 10)!!
		assertEquals(ConnectorMessageReceiptState.READ, withBobReadM1[0].receiptState)
		assertEquals(ConnectorMessageReceiptState.UNREAD, withBobReadM1[1].receiptState)

		// Case 3: Peer read advances to m2 -> both m1 and m2 are READ.
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent("\$m1:example.org", "first", 1_000uL, own = true),
					remoteEvent(
						"\$m2:example.org",
						"second",
						2_000uL,
						own = true,
						readReceipts = mapOf("@bob:example.org" to Receipt(2_000uL)),
					),
				),
			),
		)
		val withBobReadM2 = client.getRecentMessages("!room:example.org", 10)!!
		assertEquals(ConnectorMessageReceiptState.READ, withBobReadM2[0].receiptState)
		assertEquals(ConnectorMessageReceiptState.READ, withBobReadM2[1].receiptState)

		// Case 4: Only own read receipt present -> not peer read, missing receipt remains unknown.
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$m1:example.org",
						"first",
						1_000uL,
						own = true,
						readReceipts = mapOf("@alice:matrix.example.org" to Receipt(1_000uL)),
					),
					remoteEvent("\$m2:example.org", "second", 2_000uL, own = true),
				),
			),
		)
		val ownOnly = client.getRecentMessages("!room:example.org", 10)!!
		assertEquals(ConnectorMessageReceiptState.UNKNOWN, ownOnly[0].receiptState)
		assertEquals(ConnectorMessageReceiptState.UNKNOWN, ownOnly[1].receiptState)
	}

	private fun loggedInClient(timeoutMs: Long = 1_000L): ReflectiveMatrixHomeserverDiscoveryClient =
		ReflectiveMatrixHomeserverDiscoveryClient(discoveryTimeoutMs = timeoutMs).also { client ->
			assertEquals(
				NONE,
				client.login("https://matrix.example.org", "alice", "swordfish"),
			)
		}

	private fun allDiffVariants(): List<TimelineDiff> = listOf(
		TimelineDiff.Reset(
			listOf(
				remoteEvent("\$reset-a:example.org", "reset-a", 1_000uL),
				remoteEvent("\$reset-b:example.org", "reset-b", 2_000uL),
			),
		),
		TimelineDiff.Clear,
		TimelineDiff.PushBack(remoteEvent("\$a:example.org", "older", 3_999uL)),
		TimelineDiff.PushFront(TimelineItem(null)),
		TimelineDiff.Append(
			listOf(
				remoteEvent("\$b:example.org", "newer", ULong.MAX_VALUE, own = true),
				TimelineItem(
					FakeTimelineEventSpec(
						EventOrTransactionId.TransactionId("local-transaction"),
						"@alice:example.org",
						"local",
						4_000uL,
						true,
					),
				),
				TimelineItem(
					FakeTimelineEventSpec(
						EventOrTransactionId.EventId("\$state:example.org"),
						"@state:example.org",
						null,
						4_500uL,
					),
				),
				remoteEvent("\$tail:example.org", "tail", 5_000uL),
			),
		),
		TimelineDiff.Insert(0u, remoteEvent("\$insert:example.org", "insert", 6_000uL)),
		TimelineDiff.Set(0u, remoteEvent("\$set:example.org", "set", 7_000uL)),
		TimelineDiff.Remove(0u),
		TimelineDiff.PopBack,
		TimelineDiff.PopFront,
		TimelineDiff.Truncate(4u),
	)

	private fun remoteEvent(
		eventId: String,
		body: String,
		timestamp: ULong,
		own: Boolean = false,
		messageType: MessageType = MessageType.Text(),
		edited: Boolean = false,
		isReply: Boolean = false,
		reactions: List<Reaction> = emptyList(),
		readReceipts: Map<String, Receipt> = emptyMap(),
		senderProfile: ProfileDetails? = null,
	): TimelineItem = TimelineItem(
		FakeTimelineEventSpec(
			EventOrTransactionId.EventId(eventId),
			if (own) "@bob:example.org" else "@alice:example.org",
			body,
			timestamp,
			own,
			messageType,
			edited,
			isReply,
			reactions,
			readReceipts = readReceipts,
			senderProfile = senderProfile,
		),
	)

	@Test
	fun `getRecentMessages maps sender profile display name to snapshot and handles blanks`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$e1:example.org",
						"with display name",
						1_000uL,
						senderProfile = ProfileDetails.Ready(displayName = "Alice In Wonderland"),
					),
					remoteEvent(
						"\$e2:example.org",
						"null display name",
						2_000uL,
						senderProfile = ProfileDetails.Ready(displayName = null),
					),
					remoteEvent(
						"\$e3:example.org",
						"blank display name",
						3_000uL,
						senderProfile = ProfileDetails.Ready(displayName = "   "),
					),
					remoteEvent(
						"\$e4:example.org",
						"pending profile",
						4_000uL,
						senderProfile = ProfileDetails.Pending,
					),
				),
			),
		)

		val messages = client.getRecentMessages("!room:example.org", 4)!!
		assertEquals(4, messages.size)
		assertEquals("Alice In Wonderland", messages[0].senderDisplayName)
		assertNull(messages[1].senderDisplayName)
		assertNull(messages[2].senderDisplayName)
		assertNull(messages[3].senderDisplayName)
	}

	@Test
	fun `getRecentMessages maps Emote to text with isEmote true and distinguishes Text and Notice`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					remoteEvent(
						"\$text:example.org",
						"plain text",
						1_000uL,
						messageType = MessageType.Text(),
						senderProfile = ProfileDetails.Ready("Alice"),
					),
					remoteEvent(
						"\$notice:example.org",
						"system notice",
						2_000uL,
						messageType = MessageType.Notice,
						senderProfile = ProfileDetails.Ready("Bot"),
					),
					remoteEvent(
						"\$emote:example.org",
						"waves happily",
						3_000uL,
						messageType = MessageType.Emote,
						senderProfile = ProfileDetails.Ready("Charlie"),
					),
				),
			),
		)

		val messages = client.getRecentMessages("!room:example.org", 3)!!
		assertEquals(3, messages.size)

		assertEquals("\$text:example.org", messages[0].eventId)
		assertEquals(ConnectorMessageType.TEXT, messages[0].type)
		assertEquals("plain text", messages[0].bodyText)
		assertEquals(false, messages[0].isEmote)
		assertEquals(false, messages[0].isAction)
		assertEquals("Alice", messages[0].senderDisplayName)

		assertEquals("\$notice:example.org", messages[1].eventId)
		assertEquals(ConnectorMessageType.TEXT, messages[1].type)
		assertEquals("system notice", messages[1].bodyText)
		assertEquals(false, messages[1].isEmote)
		assertEquals(false, messages[1].isAction)
		assertEquals("Bot", messages[1].senderDisplayName)

		assertEquals("\$emote:example.org", messages[2].eventId)
		assertEquals(ConnectorMessageType.TEXT, messages[2].type)
		assertEquals("waves happily", messages[2].bodyText)
		assertEquals(true, messages[2].isEmote)
		assertEquals(true, messages[2].isAction)
		assertEquals("Charlie", messages[2].senderDisplayName)
	}

	@Test
	fun `deduplication preserves isEmote for emotes and clears on redaction`() {
		val client = loggedInClient()
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec("!room:example.org"))
		val emoteEvent = remoteEvent(
			"\$e1:example.org",
			"waves",
			1_000uL,
			messageType = MessageType.Emote,
			senderProfile = ProfileDetails.Ready("Alice"),
		)
		val redactedEvent = TimelineItem(
			FakeTimelineEventSpec(
				EventOrTransactionId.EventId("\$e1:example.org"),
				"@alice:example.org",
				null,
				1_000uL,
				redacted = true,
			),
		)
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(listOf(emoteEvent)),
			TimelineDiff.Append(listOf(redactedEvent)),
		)

		val messages = client.getRecentMessages("!room:example.org", 1)!!
		assertEquals(1, messages.size)
		assertEquals(ConnectorMessageType.DELETED, messages[0].type)
		assertEquals(false, messages[0].isEmote)
		assertEquals("Alice", messages[0].senderDisplayName)
	}

	private fun awaitCondition(timeoutMs: Long, condition: () -> Boolean) {
		val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
		while (!condition() && System.nanoTime() < deadline) Thread.sleep(10L)
		assertTrue("condition not met before timeout", condition())
	}
}
