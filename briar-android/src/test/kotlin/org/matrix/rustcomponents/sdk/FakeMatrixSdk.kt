package org.matrix.rustcomponents.sdk

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine

/**
 * Minimal same-FQN fakes for the pinned `org.matrix.rustcomponents:sdk-android`
 * types [ReflectiveMatrixHomeserverDiscoveryClient][org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient]
 * resolves via reflection. Mirrors `org.drinkless.tdlib.Client.kt`'s same-package
 * test double for TDLib: only compiled into `:briar-android`'s test source set, so
 * it does not collide with the real AAR, which is only pulled onto any classpath
 * when `harbor.matrixConnector.enabled=true` (default test runs leave it off).
 *
 * The shapes below match the pinned `sdk-android:26.08.05` AAR's decompiled public
 * surface: `ClientBuilder.sqliteStore(SqliteStoreBuilder)`, not a `sqlitePath`/
 * `passphrase` pair on `ClientBuilder` itself; `SqliteStoreBuilder(dataPath,
 * cachePath).passphrase(String)`; `Client.session()` throwing [ClientException]
 * until a session exists; and `Client.restoreSession(Session, Continuation)`.
 */
sealed class ClientBuildException(message: String) : Exception(message) {
	class InvalidServerName : ClientBuildException("invalid server name")
	class ServerUnreachable : ClientBuildException("server unreachable")
	class Generic : ClientBuildException("generic failure")
}

/**
 * Mirrors the pinned AAR's real shape: `ClientException` is an abstract sealed base with no
 * public constructor, and `ClientException.Generic(msg, details)` is the concrete variant this
 * fake exercises. Its interface method's compiled bytecode carries no `Exceptions` attribute
 * (`javap -v` on the pinned AAR confirms no `throws` clause), so this stays a plain checked
 * [Exception], not `@Throws`-annotated here — annotating it would make the fake claim a
 * declared-throws contract the real interface does not have.
 */
sealed class ErrorKind {
	data class LimitExceeded(val retryAfterMs: ULong?) : ErrorKind()
	object Forbidden : ErrorKind()
	object ConnectionFailed : ErrorKind()
	object UnknownToken : ErrorKind()
}

sealed class ClientException(message: String) : Exception(message) {
	class Generic(val msg: String, val details: String) : ClientException(msg)
	class MatrixApi(val kind: ErrorKind, val code: String, val msg: String, val details: String) :
		ClientException(msg)
}

enum class SlidingSyncVersion { NONE, NATIVE }

enum class EncryptionState { NOT_ENCRYPTED, ENCRYPTED, UNKNOWN }

enum class VerificationState { UNKNOWN, VERIFIED, UNVERIFIED }

interface VerificationStateListener {
	fun onUpdate(state: VerificationState)
}

enum class Membership { INVITED, JOINED, LEFT, KNOCKED, BANNED }

sealed class MembershipState {
	object Join : MembershipState()
	object Invite : MembershipState()
	object Leave : MembershipState()
	object Ban : MembershipState()
	object Knock : MembershipState()
}

data class RoomMember(
	val userId: String,
	val displayName: String? = null,
	val membership: MembershipState = MembershipState.Join,
	val suggestedRoleForPowerLevel: RoomMemberRole? = null,
)

enum class RoomMemberRole { CREATOR, ADMINISTRATOR, MODERATOR, USER, UNRECOGNIZED }

class RoomMembersIterator(private val members: List<RoomMember>) : AutoCloseable {
	private var cursor = 0

	fun nextChunk(chunkSize: UInt): List<RoomMember>? {
		FakeMatrixSdkState.roomMembersChunkSizes.add(chunkSize.toInt())
		val size = chunkSize.toInt()
		if (size <= 0 || cursor >= members.size) return null
		val end = minOf(cursor + size, members.size)
		val chunk = members.subList(cursor, end)
		cursor = end
		return chunk
	}

	override fun close() {
		FakeMatrixSdkState.roomMembersIteratorCloseCount++
	}
}

open class RoomVisibility {
	class Private : RoomVisibility() {
		companion object {
			@JvmField
			val INSTANCE = Private()
		}
	}

	class Public : RoomVisibility() {
		companion object {
			@JvmField
			val INSTANCE = Public()
		}
	}
}

enum class RoomPreset {
	PRIVATE_CHAT,
	PUBLIC_CHAT,
	TRUSTED_PRIVATE_CHAT,
}

class CreateRoomParameters(
	val name: String? = null,
	val topic: String? = null,
	val isEncrypted: Boolean = true,
	val isDirect: Boolean = false,
	val visibility: RoomVisibility? = null,
	val preset: RoomPreset = RoomPreset.TRUSTED_PRIVATE_CHAT,
	val invite: List<String>? = null,
	val avatar: String? = null,
	val powerLevelContentOverride: Any? = null,
	val joinRuleOverride: Any? = null,
	val historyVisibilityOverride: Any? = null,
	val canonicalAlias: String? = null,
	val isSpace: Boolean = false,
)

enum class ReceiptType { READ, READ_PRIVATE, FULLY_READ }

data class Receipt(val timestamp: ULong = 0uL)

class RoomInfo(
	val numUnreadMessages: ULong = 0uL,
	val isMarkedUnread: Boolean = false,
	val joinedMembersCount: ULong = 0uL,
	val isFavourite: Boolean = false,
	val successorRoom: SuccessorRoom? = null,
	val numUnreadMentions: ULong = 0uL,
) {
	fun destroy() {
		FakeMatrixSdkState.roomInfoDestroyCount++
	}
}

class SuccessorRoom(val roomId: String)

/** Mirrors the pinned AAR's real shape: synchronous `id()`/`displayName()`/`isSpace()`/`membership()`. */
class Room(
	private val roomId: String,
	private val roomDisplayName: String?,
	private val space: Boolean,
	private val roomMembership: Membership,
	private val unreadMessagesCount: ULong? = null,
	private val roomTopic: String? = null,
	private val direct: Boolean? = null,
	private val roomEncryptionState: EncryptionState? = null,
	private val joinedMembersCount: ULong? = null,
	private val roomAlias: String? = null,
) {
	fun id(): String = roomId
	fun displayName(): String? = roomDisplayName
	suspend fun isEncrypted(): Boolean = false
	suspend fun isDirect(): Boolean = direct ?: error("Direct flag unavailable")
	fun topic(): String? = roomTopic
	fun canonicalAlias(): String? = roomAlias
	fun isSpace(): Boolean = space
	fun membership(): Membership = roomMembership
	fun encryptionState(): EncryptionState = roomEncryptionState ?: FakeMatrixSdkState.encryptionState

	suspend fun latestEncryptionState(): EncryptionState = encryptionState()

	suspend fun roomInfo(): RoomInfo {
		FakeMatrixSdkState.roomInfoCallCount++
		FakeMatrixSdkState.roomInfoFailureToThrow?.let { throw it }
		if (unreadMessagesCount == null && joinedMembersCount == null) {
			throw ClientException.Generic("no roomInfo", "no roomInfo")
		}
		return RoomInfo(
			unreadMessagesCount ?: 0uL,
			FakeMatrixSdkState.markedUnreadRooms[roomId] == true,
			joinedMembersCount ?: 0uL,
			roomId in FakeMatrixSdkState.favouriteRooms,
			FakeMatrixSdkState.successorRooms[roomId]?.let(::SuccessorRoom),
			FakeMatrixSdkState.unreadMentions[roomId] ?: 0uL,
		)
	}

	suspend fun timeline(): Timeline {
		FakeMatrixSdkState.timelineCallCount++
		FakeMatrixSdkState.timelineFailureToThrow?.let { throw it }
		val timeline = Timeline()
		if (!FakeMatrixSdkState.timelineSuspendAsynchronously) return timeline
		return suspendCoroutine { continuation ->
			Thread {
				if (FakeMatrixSdkState.timelineDelayMs > 0) {
					Thread.sleep(FakeMatrixSdkState.timelineDelayMs)
				}
				continuation.resume(timeline)
			}.start()
		}
	}

	fun close() {
		FakeMatrixSdkState.roomCloseCount++
		FakeMatrixSdkState.closedRoomHandles.add(roomId)
	}

	suspend fun markAsRead(receiptType: ReceiptType) {
		FakeMatrixSdkState.markAsReadCallCount++
		FakeMatrixSdkState.lastMarkAsReadRoomId = roomId
		FakeMatrixSdkState.lastMarkAsReadReceiptType = receiptType
		FakeMatrixSdkState.markAsReadFailureToThrow?.let { throw it }
		if (roomId in FakeMatrixSdkState.markAsReadFailingRooms) {
			throw ClientException.Generic("failed", "failed")
		}
	}

	suspend fun sendRaw(eventType: String, content: String) {
		FakeMatrixSdkState.rawSends.add(eventType to content)
		FakeMatrixSdkState.sendFailureToThrow?.let { throw it }
	}

	suspend fun typingNotice(typing: Boolean) {
		FakeMatrixSdkState.typingCalls.add(typing)
		FakeMatrixSdkState.typingOperation(typing)
	}

	fun subscribeToTypingNotifications(listener: TypingNotificationsListener): TaskHandle {
		FakeMatrixSdkState.typingListenerAddCount++
		synchronized(FakeMatrixSdkState.activeTypingListeners) {
			FakeMatrixSdkState.activeTypingListeners.add(listener)
		}
		return TaskHandle {
			synchronized(FakeMatrixSdkState.activeTypingListeners) {
				FakeMatrixSdkState.activeTypingListeners.remove(listener)
			}
		}
	}

	suspend fun setUnreadFlag(newValue: Boolean) {
		FakeMatrixSdkState.markedUnreadRooms[roomId] = newValue
	}

	suspend fun setIsFavourite(isFavourite: Boolean, tagOrder: Double?) {
		FakeMatrixSdkState.favouriteWrites.add(Triple(roomId, isFavourite, tagOrder))
		FakeMatrixSdkState.favouriteFailureToThrow?.let { throw it }
		if (FakeMatrixSdkState.favouriteSyncDelayed) return
		if (isFavourite) {
			FakeMatrixSdkState.favouriteRooms.add(roomId)
		} else {
			FakeMatrixSdkState.favouriteRooms.remove(roomId)
		}
	}

	suspend fun join() {
		FakeMatrixSdkState.joinCalls++
		FakeMatrixSdkState.onJoin?.invoke()
		if (FakeMatrixSdkState.joinFails) throw ClientException.Generic("failed", "failed")
		FakeMatrixSdkState.roomsToReturn = FakeMatrixSdkState.roomsToReturn.map {
			if (it.roomId == roomId) it.copy(membership = Membership.JOINED) else it
		}
	}

	suspend fun leave() {
		FakeMatrixSdkState.leaveCalls++
		if (FakeMatrixSdkState.leaveFails) throw ClientException.Generic("failed", "failed")
		FakeMatrixSdkState.roomsToReturn = FakeMatrixSdkState.roomsToReturn.filter { it.roomId != roomId }
	}

	fun rawName(): String? {
		FakeMatrixSdkState.rawNameFailureToThrow?.let { throw it }
		return roomDisplayName
	}

	suspend fun setName(name: String) {
		FakeMatrixSdkState.roomNameWrites.add(roomId to name)
		FakeMatrixSdkState.setNameFailureToThrow?.let { throw it }
	}

	suspend fun setTopic(topic: String) = with(FakeMatrixSdkState) {
		roomTopicWrites.add(roomId to topic)
		setTopicFailureToThrow?.let { throw it }
		roomsToReturn = roomsToReturn.map {
			if (it.roomId == roomId) it.copy(topic = topic) else it
		}
	}

	suspend fun inviteUserById(userId: String) = with(FakeMatrixSdkState) {
		invitedUsers.add(roomId to userId)
		inviteUserFailureToThrow?.let { throw it }
		roomMembersByRoom += roomId to
			(roomMembersByRoom[roomId].orEmpty() + RoomMember(userId, null, MembershipState.Invite))
	}

	suspend fun kickUser(userId: String, reason: String?) = with(FakeMatrixSdkState) {
		kickedUsers.add(Triple(roomId, userId, reason))
		kickUserFailureToThrow?.let { throw it }
	}

	suspend fun banUser(userId: String, reason: String?) = with(FakeMatrixSdkState) {
		bannedUsers.add(Triple(roomId, userId, reason))
		banUserFailureToThrow?.let { throw it }
	}

	suspend fun getPowerLevels() = RoomPowerLevels(FakeMatrixSdkState.canBan)

	suspend fun reportContent(eventId: String, reason: String?) = with(FakeMatrixSdkState) {
		reportedContent.add(Triple(roomId, eventId, reason))
		reportContentFailureToThrow?.let { throw it }
	}

	suspend fun member(userId: String): RoomMember = FakeMatrixSdkState.roomMembersByRoom[roomId]
		?.firstOrNull { it.userId == userId }
		?: throw ClientException.Generic("Room member not found", "")

	suspend fun members(): RoomMembersIterator {
		FakeMatrixSdkState.roomMembersCallCount++
		FakeMatrixSdkState.roomMembersFailureToThrow?.let { throw it }
		val iterator = RoomMembersIterator(FakeMatrixSdkState.roomMembersByRoom[roomId].orEmpty())
		val onContinuation = FakeMatrixSdkState.onRoomMembersContinuation
		if (onContinuation != null) {
			return suspendCoroutine { continuation -> onContinuation(continuation, iterator) }
		}
		return iterator
	}
}

class RoomPowerLevels(private val ban: Boolean) {
	fun canOwnUserBan() = ban
	fun destroy() = Unit
}

interface TimelineListener {
	fun onUpdate(diffs: List<TimelineDiff>)
}

interface TypingNotificationsListener {
	fun call(typingUserIds: List<String>)
}

class Timeline {
	private val ownedListeners = mutableListOf<TimelineListener>()

	suspend fun addListener(listener: TimelineListener): TaskHandle {
		FakeMatrixSdkState.listenerAddCount++
		FakeMatrixSdkState.timelineOperationOrder.add("listener")
		val task = TaskHandle {
			FakeMatrixSdkState.activeTimelineListeners.remove(listener)
		}
		FakeMatrixSdkState.activeTimelineListeners.add(listener)
		ownedListeners.add(listener)
		if (!FakeMatrixSdkState.listenerRegistrationSuspendAsynchronously) {
			deliverTimelineUpdate(listener)
			return task
		}
		return suspendCoroutine { continuation ->
			Thread {
				if (FakeMatrixSdkState.listenerRegistrationDelayMs > 0) {
					Thread.sleep(FakeMatrixSdkState.listenerRegistrationDelayMs)
				}
				continuation.resume(task)
				deliverTimelineUpdate(listener)
			}.start()
		}
	}

	suspend fun paginateBackwards(numEvents: UShort): Boolean {
		FakeMatrixSdkState.paginationCallCount++
		FakeMatrixSdkState.paginationRequestedEventCounts.add(numEvents.toInt())
		FakeMatrixSdkState.timelineOperationOrder.add("paginateBackwards")
		FakeMatrixSdkState.paginationFailureToThrow?.let { throw it }
		return FakeMatrixSdkState.paginationHitTimelineStart
	}

	/** Mirrors the pinned AAR's real shape: synchronous, builds an owned closeable value. */
	fun createMessageContent(messageType: MessageType): RoomMessageEventContentWithoutRelation {
		FakeMatrixSdkState.createMessageContentCallCount++
		FakeMatrixSdkState.lastCreatedMessageType = messageType
		return RoomMessageEventContentWithoutRelation(messageType)
	}

	suspend fun send(content: RoomMessageEventContentWithoutRelation): SendHandle {
		FakeMatrixSdkState.sendCallCount++
		FakeMatrixSdkState.lastSentContent = content
		FakeMatrixSdkState.sendFailureToThrow?.let { throw it }
		val handle = SendHandle()
		if (!FakeMatrixSdkState.sendSuspendAsynchronously) return handle
		return suspendCoroutine { continuation ->
			Thread {
				if (FakeMatrixSdkState.sendDelayMs > 0) Thread.sleep(FakeMatrixSdkState.sendDelayMs)
				continuation.resume(handle)
			}.start()
		}
	}

	/** Mirrors the pinned AAR's real shape: suspend, returns `Unit` (MX-057). */
	suspend fun sendReply(msg: RoomMessageEventContentWithoutRelation, eventId: String) {
		FakeMatrixSdkState.sendCallCount++
		FakeMatrixSdkState.lastSentContent = msg
		FakeMatrixSdkState.lastReplyToEventId = eventId
		FakeMatrixSdkState.sendFailureToThrow?.let { throw it }
	}

	/** Mirrors the pinned AAR's suspend lookup (MX-058); unknown ids throw like the SDK. */
	fun retryDecryption(sessionIds: List<String>) {
		FakeMatrixSdkState.decryptionRetryCount++
		FakeMatrixSdkState.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(
					TimelineItem(
						FakeTimelineEventSpec(
							EventOrTransactionId.EventId("\$encrypted"),
							"@bob:example.org",
							sessionIds.single(),
							1_000uL,
						),
					),
				),
			),
		)
	}

	suspend fun getEventTimelineItemByEventId(eventId: String): EventTimelineItem =
		FakeMatrixSdkState.eventItemsById[eventId]?.toEventTimelineItem()
			?: throw ClientException.Generic("not found", "not found")

	suspend fun edit(eventOrTransactionId: EventOrTransactionId, newContent: EditedContent) {
		FakeMatrixSdkState.editCallCount++
		FakeMatrixSdkState.lastEditedEventId =
			(eventOrTransactionId as EventOrTransactionId.EventId).eventId
		FakeMatrixSdkState.lastEditedContent = newContent
		FakeMatrixSdkState.editFailureToThrow?.let { throw it }
	}

	suspend fun toggleReaction(eventOrTransactionId: EventOrTransactionId, key: String): Boolean {
		FakeMatrixSdkState.toggleReactionCallCount++
		FakeMatrixSdkState.lastReactionEventId =
			(eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId
		FakeMatrixSdkState.lastReactionKey = key
		FakeMatrixSdkState.toggleReactionFailureToThrow?.let { throw it }
		FakeMatrixSdkState.onToggleReaction?.invoke()
		val eventId = (eventOrTransactionId as? EventOrTransactionId.EventId)?.eventId
		var added = true
		if (eventId != null && FakeMatrixSdkState.eventItemsById.containsKey(eventId)) {
			val existingSpec = FakeMatrixSdkState.eventItemsById[eventId]!!
			val currentUserId = FakeMatrixSdkState.currentUserId ?: "@alice:matrix.example.org"
			val existingReaction = existingSpec.reactions.firstOrNull { it.key == key }
			val hasOwn = existingReaction?.senders?.any { it.senderId == currentUserId } == true
			val newReactions = if (hasOwn) {
				added = false
				val updatedSenders = existingReaction!!.senders.filter { it.senderId != currentUserId }
				if (updatedSenders.isEmpty()) {
					existingSpec.reactions.filter { it.key != key }
				} else {
					existingSpec.reactions.map {
						if (it.key == key) it.copy(senders = updatedSenders) else it
					}
				}
			} else {
				added = true
				if (existingReaction != null) {
					existingSpec.reactions.map {
						if (it.key == key) it.copy(senders = it.senders + ReactionSenderData(currentUserId)) else it
					}
				} else {
					existingSpec.reactions + Reaction(key, listOf(ReactionSenderData(currentUserId)))
				}
			}
			FakeMatrixSdkState.eventItemsById =
				FakeMatrixSdkState.eventItemsById + (eventId to existingSpec.copy(reactions = newReactions))
		}
		if (FakeMatrixSdkState.toggleReactionSuspendAsynchronously) {
			if (FakeMatrixSdkState.toggleReactionCancellable) {
				return kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
					continuation.invokeOnCancellation {
						FakeMatrixSdkState.toggleReactionCancelled = true
					}
					if (FakeMatrixSdkState.onToggleReactionContinuation != null) {
						FakeMatrixSdkState.onToggleReactionContinuation?.invoke(continuation)
					} else {
						continuation.resume(added)
					}
				}
			} else {
				return kotlin.coroutines.suspendCoroutine { continuation ->
					if (FakeMatrixSdkState.onToggleReactionContinuation != null) {
						FakeMatrixSdkState.onToggleReactionContinuation?.invoke(continuation)
					} else {
						continuation.resume(added)
					}
				}
			}
		}
		return added
	}

	fun sendFile(params: UploadParameters, info: FileInfo): SendAttachmentJoinHandle {
		FakeMatrixSdkState.sendFileCallCount++
		FakeMatrixSdkState.lastSendFileParams = params
		FakeMatrixSdkState.lastSendFileInfo = info
		return SendAttachmentJoinHandle()
	}

	/** Mirrors the pinned AAR's real shape: synchronous, returns an owned join handle (MX-014). */
	fun sendImage(
		params: UploadParameters,
		thumbnailSource: UploadSource?,
		imageInfo: ImageInfo,
	): SendAttachmentJoinHandle {
		FakeMatrixSdkState.sendImageCallCount++
		FakeMatrixSdkState.lastSendImageParams = params
		FakeMatrixSdkState.lastSendImageThumbnailSource = thumbnailSource
		FakeMatrixSdkState.lastSendImageInfo = imageInfo
		return SendAttachmentJoinHandle()
	}

	fun close() {
		FakeMatrixSdkState.timelineCloseCount++
		FakeMatrixSdkState.activeTimelineListeners.removeAll(ownedListeners.toSet())
		ownedListeners.clear()
	}

	private fun deliverTimelineUpdate(listener: TimelineListener) {
		val delayMs = FakeMatrixSdkState.timelineUpdateDelayMs
		val diffs = FakeMatrixSdkState.timelinePaginationSnapshots
			.getOrNull(FakeMatrixSdkState.paginationCallCount - 1)
			?: if (FakeMatrixSdkState.listenerAddCount > 1) {
				FakeMatrixSdkState.timelineDiffsAfterPagination
					?: FakeMatrixSdkState.timelineDiffsToReturn
			} else {
				FakeMatrixSdkState.timelineDiffsToReturn
			}
		if (delayMs <= 0) {
			listener.onUpdate(diffs)
			return
		}
		Thread {
			Thread.sleep(delayMs)
			listener.onUpdate(diffs)
		}.start()
	}
}

class TaskHandle(private val onCancel: (() -> Unit)? = null) {
	fun cancel() {
		FakeMatrixSdkState.taskCancelCount++
		FakeMatrixSdkState.onTaskCancel?.invoke()
		onCancel?.invoke()
	}

	fun close() {
		FakeMatrixSdkState.taskCloseCount++
		onCancel?.invoke()
	}
}

class TimelineItem(private val event: FakeTimelineEventSpec?) {
	fun asEvent(): EventTimelineItem? = event?.toEventTimelineItem()

	fun close() {
		FakeMatrixSdkState.timelineItemCloseCount++
	}
}

data class FakeTimelineEventSpec(
	val identifier: EventOrTransactionId,
	val sender: String,
	val body: String?,
	val timestamp: ULong,
	val own: Boolean = false,
	val messageType: MessageType = MessageType.Text(),
	val edited: Boolean = false,
	val isReply: Boolean = false,
	val reactions: List<Reaction> = emptyList(),
	val redacted: Boolean = false,
	val decryptionSessionId: String? = null,
	val editable: Boolean = own,
	val readReceipts: Map<String, Receipt> = emptyMap(),
	val senderProfile: ProfileDetails? = null,
	val mentions: Mentions? = null,
	val sticker: Boolean = false,
	val poll: MsgLikeKind.Poll? = null,
	val membership: TimelineItemContent.RoomMembership? = null,
	val contentOverride: TimelineItemContent? = null,
	val threadRoot: String? = null,
) {
	fun toEventTimelineItem(): EventTimelineItem {
		val content = contentOverride ?: membership ?: if (redacted) {
			TimelineItemContent.MsgLike(MsgLikeContent(MsgLikeKind.Redacted))
		} else if (decryptionSessionId != null) {
			TimelineItemContent.MsgLike(
				MsgLikeContent(
					MsgLikeKind.UnableToDecrypt(
						EncryptedMessage.MegolmV1AesSha2(decryptionSessionId),
					),
				),
			)
		} else if (poll != null) {
			TimelineItemContent.MsgLike(
				MsgLikeContent(poll, reactions = reactions, threadRoot = threadRoot),
			)
		} else if (sticker) {
			TimelineItemContent.MsgLike(
				MsgLikeContent(
					MsgLikeKind.Sticker(body.orEmpty()),
					inReplyTo = if (isReply) InReplyToDetails() else null,
					reactions = reactions,
					threadRoot = threadRoot,
				),
			)
		} else if (body == null) {
			TimelineItemContent.Other
		} else {
			TimelineItemContent.MsgLike(
				MsgLikeContent(
					MsgLikeKind.Message(MessageContent(messageType, body, edited, mentions)),
					inReplyTo = if (isReply) InReplyToDetails() else null,
					reactions = reactions,
					threadRoot = threadRoot,
				),
			)
		}
		return EventTimelineItem(
			identifier,
			sender,
			own,
			content,
			timestamp,
			editable,
			readReceipts,
			senderProfile,
		)
	}
}

sealed class ProfileDetails {
	class Ready(
		val displayName: String? = null,
		val displayNameAmbiguous: Boolean = false,
		val avatarUrl: String? = null,
	) : ProfileDetails()

	object Unavailable : ProfileDetails()
	object Pending : ProfileDetails()
	class Error(val message: String) : ProfileDetails()
}

sealed class EventOrTransactionId {
	class EventId(val eventId: String) : EventOrTransactionId()
	class TransactionId(val transactionId: String) : EventOrTransactionId()
}

class EventTimelineItem(
	val eventOrTransactionId: EventOrTransactionId,
	val sender: String,
	private val own: Boolean,
	val content: TimelineItemContent,
	val timestamp: ULong,
	private val editable: Boolean = own,
	val readReceipts: Map<String, Receipt> = emptyMap(),
	val senderProfile: ProfileDetails? = null,
) {
	fun isOwn(): Boolean = own
	fun isEditable(): Boolean = editable

	fun destroy() {
		FakeMatrixSdkState.eventTimelineItemDestroyCount++
		content.destroy()
	}
}

enum class MembershipChange {
	NONE,
	ERROR,
	JOINED,
	LEFT,
	BANNED,
	UNBANNED,
	KICKED,
	INVITED,
	KICKED_AND_BANNED,
	INVITATION_ACCEPTED,
	INVITATION_REJECTED,
	INVITATION_REVOKED,
	KNOCKED,
	KNOCK_ACCEPTED,
	KNOCK_RETRACTED,
	KNOCK_DENIED,
	NOT_IMPLEMENTED,
}

sealed class TimelineItemContent {
	abstract fun destroy()

	class RoomMembership(
		val userId: String,
		val userDisplayName: String?,
		val change: MembershipChange?,
		val reason: String? = null,
	) : TimelineItemContent() {
		override fun destroy() = Unit
	}

	object CallInvite : TimelineItemContent() {
		override fun destroy() = Unit
	}

	class RtcNotification : TimelineItemContent() {
		override fun destroy() = Unit
	}

	class MsgLike(val content: MsgLikeContent) : TimelineItemContent() {
		override fun destroy() = content.destroy()
	}

	object Other : TimelineItemContent() {
		override fun destroy() {
			FakeMatrixSdkState.otherContentDestroyCount++
		}
	}
}

class MsgLikeContent(
	val kind: MsgLikeKind,
	private val inReplyTo: InReplyToDetails? = null,
	val reactions: List<Reaction> = emptyList(),
	val threadRoot: String? = null,
) {
	fun getInReplyTo(): InReplyToDetails? = inReplyTo

	fun destroy() {
		kind.destroy()
		inReplyTo?.destroy()
	}
}

data class Reaction(val key: String, val senders: List<ReactionSenderData>)

data class ReactionSenderData(val senderId: String = "", val timestamp: ULong = 0uL)

class InReplyToDetails {
	fun eventId(): String = "\$original:example.org"
	fun event(): EmbeddedEventDetails = if (FakeMatrixSdkState.replyUnavailable) {
		EmbeddedEventDetails.Unavailable
	} else {
		EmbeddedEventDetails.Ready(
			TimelineItemContent.MsgLike(
				MsgLikeContent(
					MsgLikeKind.Message(MessageContent(MessageType.Text(), "original", false, null)),
				),
			),
		)
	}
	fun destroy() {
		FakeMatrixSdkState.inReplyToDetailsDestroyCount++
	}
}

sealed class EmbeddedEventDetails {
	object Unavailable : EmbeddedEventDetails() {
		fun destroy() = Unit
	}
	class Ready(val content: TimelineItemContent) : EmbeddedEventDetails() {
		fun destroy() {
			content.destroy()
		}
	}
}

sealed class EncryptedMessage {
	class MegolmV1AesSha2(val sessionId: String) : EncryptedMessage()
}

enum class PollKind { DISCLOSED, UNDISCLOSED }

data class PollAnswer(val id: String, val text: String)

sealed class MsgLikeKind {
	class UnableToDecrypt(val msg: EncryptedMessage) : MsgLikeKind() {
		override fun destroy() = Unit
	}

	abstract fun destroy()

	object Redacted : MsgLikeKind() {
		override fun destroy() = Unit
	}

	class Sticker(val body: String) : MsgLikeKind() {
		override fun destroy() = Unit
	}

	class Poll(
		val question: String,
		val endTime: ULong? = null,
		val hasBeenEdited: Boolean = false,
		val kind: PollKind = PollKind.DISCLOSED,
		val answers: List<PollAnswer> = emptyList(),
		val votes: Map<String, List<String>> = emptyMap(),
		val maxSelections: ULong = 1uL,
	) : MsgLikeKind() {
		override fun destroy() = Unit
	}

	class Message(val content: MessageContent) : MsgLikeKind() {
		override fun destroy() = content.destroy()
	}
}

sealed class MessageType {
	/**
	 * Mirrors the pinned AAR's real shape (MX-013): a class carrying a [TextMessageContent], not
	 * a parameterless singleton, since `Timeline.createMessageContent` requires building one from
	 * plain text to send. The default keeps every pre-existing `MessageType.Text` incoming-message
	 * fixture usage compiling unchanged.
	 */
	class Text(val content: TextMessageContent = TextMessageContent("", null)) : MessageType()
	open class Image(val content: ImageMessageContent? = null) : MessageType() {
		companion object : Image(null)
	}
	open class Video(val content: VideoMessageContent? = null) : MessageType() {
		companion object : Video(null)
	}
	open class Audio(val content: AudioMessageContent? = null) : MessageType() {
		companion object : Audio(null)
	}
	open class File(val content: FileMessageContent? = null) : MessageType() {
		companion object : File(null)
	}
	object Gallery : MessageType()
	object Location : MessageType()
	object Notice : MessageType()
	open class Emote(val content: EmoteMessageContent? = null) : MessageType() {
		companion object : Emote(null)
	}
	object Other : MessageType()
}

class EmoteMessageContent(val body: String = "", val formatted: FormattedBody? = null)

class VideoInfo(val duration: java.time.Duration?, val mimetype: String?, val size: ULong?)

class VideoMessageContent(val filename: String, val info: VideoInfo?)

class AudioInfo(val duration: java.time.Duration?, val mimetype: String?, val size: ULong?)

class UnstableAudioDetailsContent(val duration: java.time.Duration?)

class AudioMessageContent(
	val filename: String,
	val info: AudioInfo?,
	val audio: UnstableAudioDetailsContent? = null,
)

class FileMessageContent(
	val filename: String,
	val caption: String? = null,
	val formattedCaption: FormattedBody? = null,
	val source: MediaSource? = null,
	val info: FileInfo? = null,
) {
	fun destroy() {
		FakeMatrixSdkState.messageContentDestroyCount++
	}
}

class ImageMessageContent(
	val filename: String,
	val caption: String? = null,
	val formattedCaption: FormattedBody? = null,
	val source: MediaSource? = null,
	val info: ImageInfo? = null,
) {
	fun destroy() {
		FakeMatrixSdkState.messageContentDestroyCount++
	}
}

/** Mirrors the pinned AAR's real shape: `TextMessageContent(String body, FormattedBody formatted)`. */
class TextMessageContent(val body: String, val formatted: FormattedBody?)

/** Mirrors the pinned AAR's real shape: `FormattedBody(MessageFormat format, String body)`. Not
 * exercised by any current send path, which always passes a null `formatted` body. */
class FormattedBody(val format: Any? = null, val body: String = "")

class MessageContent(
	val msgType: MessageType,
	val body: String,
	val isEdited: Boolean,
	val mentions: Mentions? = null,
) {
	fun destroy() {
		FakeMatrixSdkState.messageContentDestroyCount++
	}
}

/** Mirrors the pinned AAR's real shape: an owned closeable value `Timeline.send` consumes. */
class RoomMessageEventContentWithoutRelation(val messageType: MessageType) {
	fun close() {
		FakeMatrixSdkState.roomMessageEventContentCloseCount++
	}
}

/** Mirrors the pinned AAR's real shape: `EditedContent.RoomMessage(content)` (MX-058). */
sealed class EditedContent {
	class RoomMessage(val content: RoomMessageEventContentWithoutRelation) : EditedContent()
}

/** Mirrors the pinned AAR's real shape: an owned closeable value `Timeline.send` returns. */
class SendHandle {
	fun close() {
		FakeMatrixSdkState.sendHandleCloseCount++
	}
}

/**
 * Mirrors the pinned AAR's real shape (MX-014): `UploadSource.Data(bytes, filename)` is the only
 * variant any current send path constructs.
 */
sealed class UploadSource {
	class Data(val bytes: ByteArray, val filename: String) : UploadSource()
}

/**
 * Mirrors the pinned AAR's real shape (MX-014): `UploadParameters(source, caption,
 * formattedCaption, mentions, inReplyTo, extraContentJson)`; only [source] is non-nullable.
 * [caption], [mentions], [inReplyTo], and [extraContentJson] are not exercised by any current send
 * path, which always passes null for them.
 */
class UploadParameters(
	val source: UploadSource,
	val caption: String?,
	val formattedCaption: FormattedBody?,
	val mentions: Mentions?,
	val inReplyTo: String?,
	val extraContentJson: String?,
)

/** Mirrors the pinned AAR's structured mentions; send paths do not populate them. */
class Mentions(val userIds: List<String> = emptyList(), val room: Boolean = false)

/** Unconstructed stand-in for the pinned AAR's `ThumbnailInfo`; MX-014 sends no thumbnail. */
class ThumbnailInfo

/** Stand-in for the pinned AAR's `MediaSource`; supports url and json constructor/converters (MX-053). */
class MediaSource(val url: String = "", val json: String = "") {
	fun url(): String = url
	fun toJson(): String = json.ifEmpty { url }
	fun destroy() {
		FakeMatrixSdkState.mediaSourceDestroyCount++
	}

	companion object {
		@JvmStatic
		fun fromJson(json: String): MediaSource = MediaSource(url = json, json = json)

		@JvmStatic
		fun fromUrl(url: String): MediaSource = MediaSource(url = url, json = url)
	}
}

class MediaFileHandle(private val tempDir: java.io.File?, private val path: String) :
	AutoCloseable {
	constructor(path: String) : this(null, path)

	fun path(): String = path
	fun persist(newPath: String): Boolean {
		val dest = java.io.File(newPath)
		val src = java.io.File(path)
		if (!src.exists()) return false
		dest.parentFile?.mkdirs()
		return try {
			src.copyTo(dest, overwrite = true)
			src.delete()
			true
		} catch (e: Exception) {
			false
		}
	}
	fun destroy() {
		FakeMatrixSdkState.mediaFileHandleDestroyCount++
		tempDir?.deleteRecursively()
	}
	override fun close() {
		destroy()
	}
}

/** FileInfo has the same synthetic ULong constructor marker as ImageInfo in the pinned AAR. */
class FileInfo(
	val mimetype: String?,
	val size: ULong?,
	val thumbnailInfo: ThumbnailInfo?,
	val thumbnailSource: MediaSource?,
) {
	fun destroy() {
		FakeMatrixSdkState.fileInfoDestroyCount++
	}
}

/**
 * Mirrors the pinned AAR's real shape (MX-014): `ImageInfo`'s public constructor takes an unused
 * `DefaultConstructorMarker` parameter after every real field, verified over javap against the
 * pinned AAR -- not a normal Kotlin default-argument bitmask constructor, so the reflective
 * production caller passes `null` positionally for it, the same as every other nullable field.
 */
class ImageInfo(
	val height: ULong?,
	val width: ULong?,
	val mimetype: String?,
	val size: ULong?,
	val thumbnailInfo: ThumbnailInfo?,
	val thumbnailSource: MediaSource?,
	val blurhash: String?,
	val isAnimated: Boolean?,
) {
	fun destroy() {
		FakeMatrixSdkState.imageInfoDestroyCount++
	}
}

/**
 * Mirrors the pinned AAR's real shape (MX-014): `RoomException` is an abstract sealed base with no
 * public constructor; `Generic` is the concrete variant this fake exercises.
 */
sealed class RoomException(message: String) : Exception(message) {
	class Generic(val msg: String) : RoomException(msg)
}

/**
 * Mirrors the pinned AAR's real shape (MX-014): an owned closeable value `Timeline.sendImage`
 * returns, whose suspend `join()` throws [RoomException] on failure instead of returning one.
 */
class SendAttachmentJoinHandle {
	fun cancel() {
		FakeMatrixSdkState.imageCancelCount++
	}

	suspend fun join() {
		FakeMatrixSdkState.joinCallCount++
		FakeMatrixSdkState.joinFailureToThrow?.let { throw it }
		if (!FakeMatrixSdkState.joinSuspendAsynchronously) {
			FakeMatrixSdkState.onImageJoined?.invoke()
			return
		}
		return suspendCoroutine { continuation ->
			Thread {
				if (FakeMatrixSdkState.joinDelayMs > 0) Thread.sleep(FakeMatrixSdkState.joinDelayMs)
				continuation.resume(Unit)
				FakeMatrixSdkState.joinFinished.countDown()
			}.start()
		}
	}

	fun close() {
		FakeMatrixSdkState.sendAttachmentJoinHandleCloseCount++
	}
}

sealed class TimelineDiff {
	protected abstract val ownedItems: List<TimelineItem>

	fun destroy() {
		FakeMatrixSdkState.timelineDiffDestroyCount++
		ownedItems.forEach(TimelineItem::close)
	}

	class Append(val values: List<TimelineItem>) : TimelineDiff() {
		override val ownedItems = values
	}

	object Clear : TimelineDiff() {
		override val ownedItems = emptyList<TimelineItem>()
	}

	class Insert(val index: UInt, val value: TimelineItem) : TimelineDiff() {
		override val ownedItems = listOf(value)
	}

	object PopBack : TimelineDiff() {
		override val ownedItems = emptyList<TimelineItem>()
	}

	object PopFront : TimelineDiff() {
		override val ownedItems = emptyList<TimelineItem>()
	}

	class PushBack(val value: TimelineItem) : TimelineDiff() {
		override val ownedItems = listOf(value)
	}

	class PushFront(val value: TimelineItem) : TimelineDiff() {
		override val ownedItems = listOf(value)
	}

	class Remove(val index: UInt) : TimelineDiff() {
		override val ownedItems = emptyList<TimelineItem>()
	}

	class Reset(val values: List<TimelineItem>) : TimelineDiff() {
		override val ownedItems = values
	}

	class Set(val index: UInt, val value: TimelineItem) : TimelineDiff() {
		override val ownedItems = listOf(value)
	}

	class Truncate(val length: UInt) : TimelineDiff() {
		override val ownedItems = emptyList<TimelineItem>()
	}
}

class Session(
	accessToken: String,
	val refreshToken: String?,
	val userId: String,
	val deviceId: String,
	val homeserverUrl: String,
	val oauthData: String?,
	val slidingSyncVersion: SlidingSyncVersion,
) {
	init {
		FakeMatrixSdkState.onSessionConstruct?.invoke()
	}
	private val token = accessToken
	val accessToken: String get() {
		FakeMatrixSdkState.onSessionRead?.invoke()
		return token
	}
}

/**
 * Mirrors the pinned SDK's `ClientSessionDelegate`: the app-supplied keychain bridge the SDK
 * calls back into whenever it saves or looks up a `Session`, in particular after an internal
 * token refresh. `retrieveSessionFromKeychain` returns a `@NotNull Session` with no declared
 * `throws` clause in the pinned AAR's bytecode. Harbor's delegate implements this interface
 * directly so a thrown [ClientException] reaches the SDK without a dynamic-proxy wrapper.
 */
interface ClientSessionDelegate {
	fun retrieveSessionFromKeychain(userId: String): Session
	fun saveSessionInKeychain(session: Session)
}

class Client internal constructor(
	private val homeserverUrl: String?,
	private val sessionDelegate: ClientSessionDelegate?,
) {
	suspend fun getNotificationSettings(): NotificationSettings = NotificationSettings()
	private var session: Session? = null
	private val sessionVerificationController = SessionVerificationController(this)
	private val clientEncryption = Encryption()

	fun syncService(): SyncServiceBuilder = SyncServiceBuilder()

	@Suppress("UNUSED_PARAMETER")
	suspend fun syncOnceV2(settings: SyncSettingsV2? = null): SyncResponseV2 {
		FakeMatrixSdkState.syncOnceCalls++
		return SyncResponseV2()
	}

	suspend fun getSessionVerificationController(): SessionVerificationController =
		sessionVerificationController

	fun encryption(): Encryption = clientEncryption

	fun roomDirectorySearch() = RoomDirectorySearch()

	@Suppress("UNUSED_PARAMETER")
	suspend fun joinRoomByIdOrAlias(identifier: String, servers: List<String>): Room {
		FakeMatrixSdkState.joinCalls++
		if (FakeMatrixSdkState.joinFails) throw ClientException.Generic("denied", "private response")
		val id = if (identifier.startsWith("#")) "!resolved:example.org" else identifier
		FakeMatrixSdkState.roomsToReturn = listOf(FakeRoomSpec(id, membership = Membership.JOINED))
		return getRoom(id)!!
	}

	suspend fun createRoom(parameters: CreateRoomParameters): String {
		FakeMatrixSdkState.createRoomCalls++
		FakeMatrixSdkState.lastCreateRoomParameters = parameters
		val onContinuation = FakeMatrixSdkState.onCreateRoomContinuation
		if (onContinuation != null) {
			return suspendCoroutine { continuation ->
				onContinuation(continuation)
			}
		}
		val custom = FakeMatrixSdkState.createRoomCustom
		if (custom != null) {
			return custom(parameters)
		}
		val error = FakeMatrixSdkState.createRoomError
		if (error != null) throw error
		if (FakeMatrixSdkState.createRoomFails) {
			throw ClientException.Generic(
				"denied",
				"private response",
			)
		}
		val id = FakeMatrixSdkState.roomIdToReturnOnCreate ?: "!created:example.org"
		FakeMatrixSdkState.roomsToReturn = listOf(
			FakeRoomSpec(id, membership = Membership.JOINED, isDirect = parameters.isDirect),
		)
		return id
	}

	fun homeserver(): String? = homeserverUrl

	/** Throws like the real SDK until a session exists from [login] or [restoreSession]. */
	fun session(): Session = session ?: throw ClientException.Generic("no session", "no session")

	/** Mirrors the pinned AAR's real shape: synchronous, returns a fresh `Room` handle per call. */
	@Suppress("UNCHECKED_CAST")
	fun rooms(): List<Room> = FakeMatrixSdkState.roomsToReturn.map { fake ->
		if (fake.malformedRoomId) {
			MalformedRoom(fake.roomId, fake.displayName, fake.isSpace, fake.membership)
		} else {
			Room(
				fake.roomId,
				fake.displayName,
				fake.isSpace,
				fake.membership,
				fake.unreadMessagesCount,
				fake.topic,
				fake.isDirect,
				fake.encryptionState,
				fake.joinedMembersCount,
				fake.canonicalAlias,
			)
		}
	} as List<Room>

	fun getRoom(roomId: String): Room? = FakeMatrixSdkState.roomsToReturn
		.firstOrNull { it.roomId == roomId }
		?.let { fake ->
			Room(
				fake.roomId,
				fake.displayName,
				fake.isSpace,
				fake.membership,
				fake.unreadMessagesCount,
				fake.topic,
				fake.isDirect,
				fake.encryptionState,
				fake.joinedMembersCount,
				fake.canonicalAlias,
			)
		}

	suspend fun login(
		username: String,
		password: String,
		initialDeviceName: String?,
		deviceId: String?,
	) {
		FakeMatrixSdkState.loginCallCount++
		FakeMatrixSdkState.loginException?.let { throw it }
		session = Session(
			accessToken = "fake-access-token",
			refreshToken = null,
			userId = "@$username:matrix.example.org",
			deviceId = "FAKEDEVICE",
			homeserverUrl = homeserverUrl.orEmpty(),
			oauthData = null,
			slidingSyncVersion = SlidingSyncVersion.NATIVE,
		)
		sessionDelegate?.saveSessionInKeychain(session!!)
		FakeMatrixSdkState.currentUserId = session?.userId
		FakeMatrixSdkState.onLogin?.invoke()
	}

	suspend fun restoreSession(session: Session) {
		FakeMatrixSdkState.restoreSessionCallCount++
		FakeMatrixSdkState.restoreSessionException?.let { throw it }
		this.session = session
		FakeMatrixSdkState.currentUserId = session.userId
	}

	fun userId(): String = session?.userId ?: throw ClientException.Generic("no session", "no session")

	suspend fun setDisplayName(name: String) {
		FakeMatrixSdkState.displayNameWrites.add(name)
		FakeMatrixSdkState.setDisplayNameFailureToThrow?.let { throw it }
	}

	suspend fun ignoredUsers(): List<String> = FakeMatrixSdkState.ignoredUsersFailureToThrow
		?.let { throw it } ?: FakeMatrixSdkState.ignoredUsers.toList()

	// As upstream: these rebuild the list from the synced copy, which never catches up here.
	suspend fun ignoreUser(userId: String) = writeIgnored(setOf(userId))
	suspend fun unignoreUser(userId: String) = writeIgnored(emptySet())
	suspend fun setAccountData(eventType: String, content: String) {
		check(eventType == "m.ignored_user_list")
		writeIgnored(Regex("\"(@[^\"]+)\":").findAll(content).map { it.groupValues[1] }.toSet())
	}
	private fun writeIgnored(ids: Set<String>) = with(FakeMatrixSdkState) {
		ignoreActions.addAll((ids - ignoredUsers).map { true to it })
		ignoreActions.addAll((ignoredUsers - ids).map { false to it })
		ignoreUserFailureToThrow?.let {
			ignoreActions.clear()
			throw it
		}
		ignoredUsers.clear()
		ignoredUsers.addAll(ids)
		afterIgnoreWrite?.invoke()
	}

	suspend fun logout() {
		FakeMatrixSdkState.onDispose?.invoke()
		FakeMatrixSdkState.logoutCallCount++
		session = null
		FakeMatrixSdkState.currentUserId = null
	}

	fun close() {
		FakeMatrixSdkState.onDispose?.invoke()
		FakeMatrixSdkState.clientCloseCount++
	}

	suspend fun getMediaThumbnail(source: MediaSource, width: ULong, height: ULong): ByteArray {
		FakeMatrixSdkState.getMediaThumbnailCallCount++
		FakeMatrixSdkState.lastMediaThumbnailSource = source
		FakeMatrixSdkState.lastMediaThumbnailWidth = width
		FakeMatrixSdkState.lastMediaThumbnailHeight = height
		FakeMatrixSdkState.onGetMediaThumbnail?.invoke()
		FakeMatrixSdkState.mediaThumbnailFailureToThrow?.let { throw it }
		return FakeMatrixSdkState.mediaThumbnailToReturn ?: ByteArray(0)
	}

	suspend fun getMediaFile(
		mediaSource: MediaSource,
		filename: String?,
		mimeType: String,
		useCache: Boolean,
		tempDir: String?,
	): MediaFileHandle {
		FakeMatrixSdkState.getMediaFileCallCount++
		coroutineContext[Job]?.invokeOnCompletion { cause ->
			if (cause is CancellationException) {
				FakeMatrixSdkState.downloadJobCancelled = true
			}
		}
		FakeMatrixSdkState.onGetMediaFile?.invoke()
		FakeMatrixSdkState.getMediaFileException?.let { throw it }
		val dirPath = tempDir ?: System.getProperty("java.io.tmpdir") ?: "."
		val dir = java.io.File(dirPath)
		dir.mkdirs()
		val handleDir = java.io.File(dir, "tempdir_" + java.util.UUID.randomUUID())
		handleDir.mkdirs()
		val targetName = filename ?: "downloaded_file"
		val file = java.io.File(handleDir, targetName)
		val bytes = FakeMatrixSdkState.mediaContentToReturn ?: "fake file content".toByteArray()
		file.writeBytes(bytes)
		return MediaFileHandle(handleDir, file.absolutePath)
	}

	/**
	 * Test-only stand-in for the SDK internally refreshing an expired access token: mirrors what
	 * a real token refresh does by mutating [session] and driving [sessionDelegate]'s save
	 * callback, so a production fix that never installs the delegate leaves this update
	 * unpersisted.
	 */
	fun simulateTokenRefresh(newAccessToken: String) {
		val current = session ?: return
		val refreshed = Session(
			accessToken = newAccessToken,
			refreshToken = current.refreshToken,
			userId = current.userId,
			deviceId = current.deviceId,
			homeserverUrl = current.homeserverUrl,
			oauthData = current.oauthData,
			slidingSyncVersion = current.slidingSyncVersion,
		)
		session = refreshed
		FakeMatrixSdkState.tokenRefreshCallCount++
		sessionDelegate?.saveSessionInKeychain(refreshed)
	}
}

/**
 * Mirrors the pinned SDK's real shape: `ClientBuilder` is `AutoCloseable`, and
 * [serverName], [inMemoryStore], and [sqliteStore] each return a distinct
 * closeable wrapper rather than mutating the receiver, so a fix that only closes
 * one instance still leaks the others.
 */
class ClientBuilder : AutoCloseable {

	fun serverName(serverName: String): ClientBuilder {
		FakeMatrixSdkState.lastServerName = serverName
		return ClientBuilder()
	}

	fun inMemoryStore(): ClientBuilder {
		FakeMatrixSdkState.inMemoryStoreCalled = true
		FakeMatrixSdkState.sqliteStoreCalled = false
		return ClientBuilder()
	}

	fun homeserverUrl(homeserverUrl: String): ClientBuilder {
		FakeMatrixSdkState.lastHomeserverUrl = homeserverUrl
		return ClientBuilder()
	}

	fun sqliteStore(storeBuilder: SqliteStoreBuilder): ClientBuilder {
		FakeMatrixSdkState.sqliteStoreCalled = true
		FakeMatrixSdkState.inMemoryStoreCalled = false
		return ClientBuilder()
	}

	fun setSessionDelegate(delegate: ClientSessionDelegate): ClientBuilder {
		FakeMatrixSdkState.lastSessionDelegate = delegate
		return ClientBuilder()
	}

	override fun close() {
		FakeMatrixSdkState.builderCloseCount++
	}

	suspend fun build(): Client {
		FakeMatrixSdkState.buildCallCount++
		FakeMatrixSdkState.failureToThrow?.let { failure ->
			if (!FakeMatrixSdkState.failAsynchronously) throw failure
		}
		if (!FakeMatrixSdkState.suspendAsynchronously) {
			return newClient()
		}
		return suspendCoroutine { continuation ->
			Thread {
				if (FakeMatrixSdkState.asyncDelayMs > 0) Thread.sleep(FakeMatrixSdkState.asyncDelayMs)
				if (FakeMatrixSdkState.buildRequiresDispatcher &&
					continuation.context[ContinuationInterceptor] == null
				) {
					return@Thread
				}
				val asyncFailure = FakeMatrixSdkState.failureToThrow
				if (asyncFailure != null && FakeMatrixSdkState.failAsynchronously) {
					continuation.resumeWithException(asyncFailure)
				} else {
					continuation.resume(newClient())
				}
			}.also {
				FakeMatrixSdkState.builds.add(it)
				it.start()
			}
		}
	}

	private fun newClient(): Client = Client(
		FakeMatrixSdkState.lastHomeserverUrl ?: FakeMatrixSdkState.homeserverUrlToReturn,
		FakeMatrixSdkState.lastSessionDelegate,
	).also {
		FakeMatrixSdkState.lastBuiltClient = it
	}
}

/** Mirrors the pinned SDK's `SqliteStoreBuilder`: also `AutoCloseable`, also wrapper-per-call. */
class SqliteStoreBuilder(dataPath: String, cachePath: String) : AutoCloseable {
	init {
		FakeMatrixSdkState.lastSqliteDataPath = dataPath
		FakeMatrixSdkState.lastSqliteCachePath = cachePath
	}

	fun passphrase(passphrase: String): SqliteStoreBuilder {
		FakeMatrixSdkState.lastPassphrase = passphrase
		return SqliteStoreBuilder(
			FakeMatrixSdkState.lastSqliteDataPath.orEmpty(),
			FakeMatrixSdkState.lastSqliteCachePath.orEmpty(),
		)
	}

	override fun close() {
		FakeMatrixSdkState.storeBuilderCloseCount++
	}
}

/** Spec for a fake `Room` [Client.rooms] returns; kept separate from [Room] so tests set up input plainly. */
data class FakeRoomSpec(
	val roomId: String,
	val displayName: String? = null,
	val isSpace: Boolean = false,
	val membership: Membership = Membership.JOINED,
	val malformedRoomId: Boolean = false,
	val unreadMessagesCount: ULong? = null,
	val topic: String? = null,
	val isDirect: Boolean? = null,
	val encryptionState: EncryptionState? = null,
	val joinedMembersCount: ULong? = null,
	val canonicalAlias: String? = null,
)

/** Test-only malformed runtime handle returned through `Client.rooms()`'s erased list type. */
class MalformedRoom(
	private val closeTrackingId: String,
	private val roomDisplayName: String?,
	private val space: Boolean,
	private val roomMembership: Membership,
) {
	fun id(): Int = 1
	fun displayName(): String? = roomDisplayName
	fun isSpace(): Boolean = space
	fun membership(): Membership = roomMembership
	fun close() {
		FakeMatrixSdkState.roomCloseCount++
		FakeMatrixSdkState.closedRoomHandles.add(closeTrackingId)
	}
}

class SessionVerificationController(private val client: Client? = null) : AutoCloseable {
	private var controllerDelegate: SessionVerificationControllerDelegate? = null

	@Volatile var isClosed = false
		private set

	init {
		FakeMatrixSdkState.activeVerificationControllers.add(this)
	}

	private fun peer(): SessionVerificationController? =
		FakeMatrixSdkState.activeVerificationControllers.firstOrNull { it !== this && !it.isClosed }

	fun setDelegate(delegate: SessionVerificationControllerDelegate) {
		if (isClosed) return
		this.controllerDelegate = delegate
	}

	suspend fun requestDeviceVerification() {
		if (isClosed) return
		FakeMatrixSdkState.verificationRequestCalls++
		if (FakeMatrixSdkState.failVerificationRequest) {
			throw IllegalStateException("forced verification request failure")
		}
		val peer = peer()
		if (peer != null) {
			val senderUserId = FakeMatrixSdkState.customVerificationRequestSenderId
				?: (
					try {
						client?.userId()
					} catch (_: Exception) {
						null
					}
					)
				?: FakeMatrixSdkState.currentUserId
				?: "@alice:matrix.example.org"
			peer.controllerDelegate?.didReceiveVerificationRequest(
				SessionVerificationRequestDetails("flow-1", "device-2", UserProfile(senderUserId)),
			)
		} else {
			controllerDelegate?.didStartSasVerification()
			controllerDelegate?.didReceiveVerificationData(
				SessionVerificationData.Emojis(FakeMatrixSdkState.defaultVerificationEmojis, byteArrayOf()),
			)
		}
	}

	suspend fun acknowledgeVerificationRequest(senderId: String, flowId: String) {
		if (isClosed) return
		FakeMatrixSdkState.verificationAcknowledgeCalls++
	}

	suspend fun acceptVerificationRequest() {
		if (isClosed) return
		FakeMatrixSdkState.verificationAcceptCalls++
		peer()?.controllerDelegate?.didAcceptVerificationRequest()
	}

	suspend fun startSasVerification() {
		if (isClosed) return
		FakeMatrixSdkState.verificationStartSasCalls++
		val peer = peer()
		controllerDelegate?.didStartSasVerification()
		peer?.controllerDelegate?.didStartSasVerification()
		val emojis = SessionVerificationData.Emojis(
			FakeMatrixSdkState.defaultVerificationEmojis,
			byteArrayOf(),
		)
		controllerDelegate?.didReceiveVerificationData(emojis)
		peer?.controllerDelegate?.didReceiveVerificationData(emojis)
	}

	suspend fun approveVerification() {
		if (isClosed) return
		FakeMatrixSdkState.verificationApproveCalls++
		val peer = peer()
		if (peer != null) {
			FakeMatrixSdkState.approvedControllers.add(this)
			if (FakeMatrixSdkState.approvedControllers.contains(peer)) {
				FakeMatrixSdkState.verified = true
				controllerDelegate?.didFinish()
				peer.controllerDelegate?.didFinish()
			}
		} else {
			FakeMatrixSdkState.verified = true
			controllerDelegate?.didFinish()
		}
	}

	suspend fun declineVerification() {
		if (isClosed) return
		FakeMatrixSdkState.verificationDeclineCalls++
		FakeMatrixSdkState.verified = false
		val peer = peer()
		controllerDelegate?.didFail()
		peer?.controllerDelegate?.didFail()
	}

	suspend fun cancelVerification() {
		if (isClosed) return
		FakeMatrixSdkState.verificationCancelCalls++
		FakeMatrixSdkState.verified = false
		val peer = peer()
		controllerDelegate?.didCancel()
		peer?.controllerDelegate?.didCancel()
	}

	override fun close() {
		isClosed = true
		FakeMatrixSdkState.approvedControllers.remove(this)
		FakeMatrixSdkState.activeVerificationControllers.remove(this)
	}
}

interface SessionVerificationControllerDelegate {
	fun didReceiveVerificationRequest(details: SessionVerificationRequestDetails)
	fun didAcceptVerificationRequest()
	fun didStartSasVerification()
	fun didReceiveVerificationData(data: SessionVerificationData)
	fun didFail()
	fun didCancel()
	fun didFinish()
}

sealed class SessionVerificationData {
	class Emojis(
		private val emojis: List<SessionVerificationEmoji>,
		private val indices: ByteArray = byteArrayOf(),
	) : SessionVerificationData() {
		fun getEmojis(): List<SessionVerificationEmoji> = emojis
		fun getIndices(): ByteArray = indices
	}
	class Decimals(private val values: List<UShort>) : SessionVerificationData() {
		fun getValues(): List<UShort> = values
	}
}

class SessionVerificationEmoji(private val symbol: String, private val description: String) {
	fun symbol(): String = symbol
	fun description(): String = description
}

class UserProfile(
	val userId: String = "@alice:matrix.example.org",
	val displayName: String? = null,
	val avatarUrl: String? = null,
)

class SessionVerificationRequestDetails(
	val flowId: String = "flow-1",
	val deviceId: String = "device-1",
	val senderProfile: UserProfile = UserProfile(),
)

class Encryption {
	fun verificationState(): VerificationState =
		if (FakeMatrixSdkState.verified) VerificationState.VERIFIED else VerificationState.UNVERIFIED

	fun verificationStateListener(listener: VerificationStateListener): TaskHandle = TaskHandle()

	suspend fun recover(recoveryKey: String) {
		FakeMatrixSdkState.recoveryKeys.add(recoveryKey)
		FakeMatrixSdkState.onRecover?.invoke()
	}
}

class SyncService : AutoCloseable {
	var isStarted = false

	suspend fun start() {
		FakeMatrixSdkState.syncServiceStartCalls++
		isStarted = true
	}

	suspend fun stop() {
		FakeMatrixSdkState.syncServiceStopCalls++
		isStarted = false
	}

	override fun close() {
		isStarted = false
	}
}

class SyncServiceBuilder : AutoCloseable {
	suspend fun finish(): SyncService {
		FakeMatrixSdkState.syncServiceFinishCalls++
		return SyncService()
	}

	override fun close() {}
}

class SyncSettingsV2(val timeoutMs: ULong? = null, val fullState: Boolean = false)

class SyncResponseV2

enum class PublicRoomJoinRule { PUBLIC, KNOCK, INVITE }

data class RoomDescription(
	val roomId: String,
	val name: String? = null,
	val topic: String? = null,
	val alias: String? = null,
	val joinRule: PublicRoomJoinRule? = PublicRoomJoinRule.PUBLIC,
	val joinedMembers: ULong = 1uL,
)

sealed class RoomDirectorySearchEntryUpdate {
	data class Reset(val values: List<RoomDescription>) : RoomDirectorySearchEntryUpdate()
}

interface RoomDirectorySearchEntriesListener {
	fun onUpdate(roomEntriesUpdate: List<RoomDirectorySearchEntryUpdate>)
}

class RoomDirectorySearch {
	private var loaded = emptyList<RoomDescription>()

	suspend fun search(filter: String?, batchSize: UInt, viaServerName: String?) {
		FakeMatrixSdkState.directorySearches.add(Triple(filter, batchSize.toInt(), viaServerName))
		FakeMatrixSdkState.onDirectorySearch(filter)
		FakeMatrixSdkState.directoryError?.let { throw it }
		loaded = FakeMatrixSdkState.directoryRooms
	}

	suspend fun results(listener: RoomDirectorySearchEntriesListener): TaskHandle {
		listener.onUpdate(listOf(RoomDirectorySearchEntryUpdate.Reset(loaded)))
		return TaskHandle { FakeMatrixSdkState.directoryCancelCount++ }
	}
}

object FakeMatrixSdkState {
	var directoryRooms: List<RoomDescription> = emptyList()
	var directoryError: Exception? = null
	var onDirectorySearch: (String?) -> Unit = {}
	val directorySearches = mutableListOf<Triple<String?, Int, String?>>()
	var directoryCancelCount = 0

	var decryptionRetryCount = 0
	val builds = mutableListOf<Thread>()
	fun awaitBuilds() {
		builds.forEach {
			it.join(3000)
			check(!it.isAlive)
		}
		builds.clear()
	}
	var lastServerName: String? = null
	var inMemoryStoreCalled = false
	var sqliteStoreCalled = false
	var homeserverUrlToReturn: String? = "https://matrix.example.org"
	var failureToThrow: ClientBuildException? = null
	var failAsynchronously = false
	var suspendAsynchronously = false

	/** Mirrors SDK 26.08.05: build() never completes unless its context has a dispatcher (MX-071a). */
	var buildRequiresDispatcher = false
	var asyncDelayMs = 0L
	var buildCallCount = 0
	var clientCloseCount = 0
	var builderCloseCount = 0
	var storeBuilderCloseCount = 0
	var lastHomeserverUrl: String? = null
	var lastSqliteDataPath: String? = null
	var lastSqliteCachePath: String? = null
	var lastPassphrase: String? = null
	var loginCallCount = 0
	var restoreSessionCallCount = 0
	var loginException: Exception? = null
	var restoreSessionException: Exception? = null
	var logoutCallCount = 0
	var tokenRefreshCallCount = 0
	var lastSessionDelegate: ClientSessionDelegate? = null
	var onSessionConstruct: (() -> Unit)? = null
	var onSessionRead: (() -> Unit)? = null
	var onLogin: (() -> Unit)? = null
	var onDispose: (() -> Unit)? = null
	var lastBuiltClient: Client? = null
	var roomsToReturn: List<FakeRoomSpec> = emptyList()
	var roomCloseCount = 0
	var joinCalls = 0
	var joinFails = false
	var onJoin: (() -> Unit)? = null
	var createRoomCalls = 0
	var lastCreateRoomParameters: CreateRoomParameters? = null
	var createRoomFails = false
	var createRoomError: Exception? = null
	var createRoomCustom: (suspend (CreateRoomParameters) -> String)? = null
	var onCreateRoomContinuation: ((kotlin.coroutines.Continuation<String>) -> Unit)? = null
	var roomIdToReturnOnCreate: String? = "!created:example.org"
	var leaveCalls = 0
	var leaveFails = false
	val closedRoomHandles = mutableListOf<String>()
	var timelineCallCount = 0
	var timelineSuspendAsynchronously = false
	var timelineDelayMs = 0L
	var listenerAddCount = 0
	var listenerRegistrationSuspendAsynchronously = false
	var listenerRegistrationDelayMs = 0L
	var timelineUpdateDelayMs = 0L
	var timelineDiffsToReturn: List<TimelineDiff> = emptyList()
	var timelineDiffsAfterPagination: List<TimelineDiff>? = null
	val timelinePaginationSnapshots = mutableListOf<List<TimelineDiff>>()
	var paginationCallCount = 0
	val paginationRequestedEventCounts = mutableListOf<Int>()
	val timelineOperationOrder = mutableListOf<String>()
	var paginationHitTimelineStart = false
	var paginationFailureToThrow: Exception? = null
	var timelineCloseCount = 0
	val activeTimelineListeners = mutableListOf<TimelineListener>()
	val activeTypingListeners = mutableListOf<TypingNotificationsListener>()
	var typingListenerAddCount = 0

	fun simulateTypingNotification(typingUserIds: List<String>) {
		val listeners = synchronized(activeTypingListeners) { activeTypingListeners.toList() }
		listeners.forEach { it.call(typingUserIds) }
	}

	/** Runs inside [TaskHandle.cancel], e.g. to emulate a native cancel awaiting callbacks. */
	var onTaskCancel: (() -> Unit)? = null

	fun simulateRemoteEvent(diffs: List<TimelineDiff>) {
		val listeners = synchronized(activeTimelineListeners) { activeTimelineListeners.toList() }
		listeners.forEach { it.onUpdate(diffs) }
	}

	var taskCancelCount = 0
	var taskCloseCount = 0
	var timelineDiffDestroyCount = 0
	var timelineItemCloseCount = 0
	var eventTimelineItemDestroyCount = 0
	var messageContentDestroyCount = 0
	var otherContentDestroyCount = 0
	var replyUnavailable = false
	var inReplyToDetailsDestroyCount = 0
	var createMessageContentCallCount = 0
	var lastCreatedMessageType: MessageType? = null
	var sendCallCount = 0
	var lastSentContent: RoomMessageEventContentWithoutRelation? = null
	var lastReplyToEventId: String? = null
	var sendFailureToThrow: ClientException? = null
	val rawSends = mutableListOf<Pair<String, String>>()
	var eventItemsById: Map<String, FakeTimelineEventSpec> = emptyMap()
	var editCallCount = 0
	var lastEditedEventId: String? = null
	var lastEditedContent: EditedContent? = null
	var editFailureToThrow: ClientException? = null
	var currentUserId: String? = null
	var toggleReactionCallCount = 0
	var lastReactionEventId: String? = null
	var lastReactionKey: String? = null
	var toggleReactionFailureToThrow: ClientException? = null
	var onToggleReaction: (() -> Unit)? = null
	var toggleReactionSuspendAsynchronously = false
	var toggleReactionCancellable = true
	var toggleReactionCancelled = false
	var onToggleReactionContinuation: ((kotlin.coroutines.Continuation<Boolean>) -> Unit)? = null
	var sendSuspendAsynchronously = false
	var sendDelayMs = 0L
	var roomMessageEventContentCloseCount = 0
	var sendHandleCloseCount = 0
	var encryptionState = EncryptionState.NOT_ENCRYPTED
	var onImageJoined: (() -> Unit)? = null
	var joinFinished = java.util.concurrent.CountDownLatch(1)
	var imageCancelCount = 0
	var sendFileCallCount = 0
	var lastSendFileParams: UploadParameters? = null
	var lastSendFileInfo: FileInfo? = null
	var fileInfoDestroyCount = 0
	var sendImageCallCount = 0
	var lastSendImageParams: UploadParameters? = null
	var lastSendImageThumbnailSource: UploadSource? = null
	var lastSendImageInfo: ImageInfo? = null
	var imageInfoDestroyCount = 0
	var joinCallCount = 0
	var joinFailureToThrow: RoomException? = null
	var joinSuspendAsynchronously = false
	var joinDelayMs = 0L
	var sendAttachmentJoinHandleCloseCount = 0
	var markAsReadCallCount = 0
	val markAsReadFailingRooms = mutableSetOf<String>()
	val typingCalls = mutableListOf<Boolean>()
	var typingOperation: suspend (Boolean) -> Unit = {}
	val markedUnreadRooms = mutableMapOf<String, Boolean>()
	val favouriteRooms = mutableSetOf<String>()
	val unreadMentions = mutableMapOf<String, ULong>()
	val favouriteWrites = mutableListOf<Triple<String, Boolean, Double?>>()
	var favouriteFailureToThrow: Exception? = null
	var favouriteSyncDelayed = false
	var lastMarkAsReadRoomId: String? = null
	var lastMarkAsReadReceiptType: ReceiptType? = null
	var markAsReadFailureToThrow: ClientException? = null
	var roomInfoCallCount = 0
	var roomInfoDestroyCount = 0
	var roomInfoFailureToThrow: Exception? = null
	var roomMembersByRoom: Map<String, List<RoomMember>> = emptyMap()
	var roomMembersCallCount = 0
	var roomMembersIteratorCloseCount = 0
	val roomMembersChunkSizes = mutableListOf<Int>()
	var roomMembersFailureToThrow: Exception? = null
	val invitedUsers = mutableListOf<Pair<String, String>>()
	var inviteUserFailureToThrow: Exception? = null
	val kickedUsers = mutableListOf<Triple<String, String, String?>>()
	var kickUserFailureToThrow: Exception? = null
	val bannedUsers = mutableListOf<Triple<String, String, String?>>()
	var banUserFailureToThrow: Exception? = null
	var canBan = true
	val roomNameWrites = mutableListOf<Pair<String, String>>()
	var setNameFailureToThrow: Exception? = null
	var rawNameFailureToThrow: Exception? = null
	val roomTopicWrites = mutableListOf<Pair<String, String>>()
	var setTopicFailureToThrow: Exception? = null
	val displayNameWrites = mutableListOf<String>()
	var setDisplayNameFailureToThrow: Exception? = null
	val recoveryKeys = mutableListOf<String>()
	var onRecover: (() -> Unit)? = null
	val reportedContent = mutableListOf<Triple<String, String, String?>>()
	var reportContentFailureToThrow: Exception? = null
	var afterIgnoreWrite: (() -> Unit)? = null
	val ignoredUsers = linkedSetOf<String>()
	val ignoreActions = mutableListOf<Pair<Boolean, String>>()
	var ignoreUserFailureToThrow: Exception? = null
	var ignoredUsersFailureToThrow: Exception? = null
	var timelineFailureToThrow: Exception? = null
	var onRoomMembersContinuation:
		((kotlin.coroutines.Continuation<RoomMembersIterator>, RoomMembersIterator) -> Unit)? = null
	var getMediaFileCallCount = 0
	var getMediaFileException: Exception? = null
	var onGetMediaFile: (suspend () -> Unit)? = null
	var mediaContentToReturn: ByteArray? = null
	var mediaFileHandleDestroyCount = 0
	var downloadJobCancelled = false
	var getMediaThumbnailCallCount = 0
	var mediaSourceDestroyCount = 0
	var mediaThumbnailFailureToThrow: Throwable? = null
	var mediaThumbnailToReturn: ByteArray? = null
	var lastMediaThumbnailSource: MediaSource? = null
	var lastMediaThumbnailWidth: ULong? = null
	var lastMediaThumbnailHeight: ULong? = null
	var onGetMediaThumbnail: (() -> Unit)? = null
	val activeVerificationControllers = mutableListOf<SessionVerificationController>()
	var peerVerificationController: SessionVerificationController? = null
	val approvedControllers = mutableSetOf<SessionVerificationController>()
	var verified = false
	var verificationRequestCalls = 0
	var verificationAcknowledgeCalls = 0
	var verificationAcceptCalls = 0
	var verificationStartSasCalls = 0
	var verificationApproveCalls = 0
	var verificationDeclineCalls = 0
	var verificationCancelCalls = 0
	var syncServiceStartCalls = 0
	var syncServiceStopCalls = 0
	var syncServiceFinishCalls = 0
	var syncOnceCalls = 0
	private val initialDefaultVerificationEmojis = listOf(
		SessionVerificationEmoji("🐶", "Dog"),
		SessionVerificationEmoji("🐱", "Cat"),
		SessionVerificationEmoji("🦊", "Fox"),
	)
	var defaultVerificationEmojis: List<SessionVerificationEmoji> = initialDefaultVerificationEmojis
	var customVerificationRequestSenderId: String? = null
	var failVerificationRequest = false

	val successorRooms = mutableMapOf<String, String>()

	fun reset() {
		rawSends.clear()
		directoryRooms = emptyList()
		directoryError = null
		onDirectorySearch = {}
		directorySearches.clear()
		directoryCancelCount = 0
		successorRooms.clear()
		decryptionRetryCount = 0
		awaitBuilds()
		failVerificationRequest = false
		customVerificationRequestSenderId = null
		defaultVerificationEmojis = initialDefaultVerificationEmojis
		activeVerificationControllers.toList().forEach { it.close() }
		peerVerificationController = null
		approvedControllers.clear()
		verified = false
		verificationRequestCalls = 0
		verificationAcknowledgeCalls = 0
		verificationAcceptCalls = 0
		verificationStartSasCalls = 0
		verificationApproveCalls = 0
		verificationDeclineCalls = 0
		verificationCancelCalls = 0
		syncServiceStartCalls = 0
		syncServiceStopCalls = 0
		syncServiceFinishCalls = 0
		syncOnceCalls = 0
		getMediaThumbnailCallCount = 0
		mediaSourceDestroyCount = 0
		mediaThumbnailFailureToThrow = null
		mediaThumbnailToReturn = null
		lastMediaThumbnailSource = null
		lastMediaThumbnailWidth = null
		lastMediaThumbnailHeight = null
		onGetMediaThumbnail = null
		getMediaFileCallCount = 0
		getMediaFileException = null
		onGetMediaFile = null
		mediaContentToReturn = null
		mediaFileHandleDestroyCount = 0
		downloadJobCancelled = false
		roomInfoCallCount = 0
		roomInfoDestroyCount = 0
		roomInfoFailureToThrow = null
		roomMembersByRoom = emptyMap()
		roomMembersCallCount = 0
		roomMembersIteratorCloseCount = 0
		roomMembersChunkSizes.clear()
		roomMembersFailureToThrow = null
		invitedUsers.clear()
		inviteUserFailureToThrow = null
		kickedUsers.clear()
		kickUserFailureToThrow = null
		bannedUsers.clear()
		banUserFailureToThrow = null
		canBan = true
		roomNameWrites.clear()
		setNameFailureToThrow = null
		rawNameFailureToThrow = null
		roomTopicWrites.clear()
		setTopicFailureToThrow = null
		displayNameWrites.clear()
		setDisplayNameFailureToThrow = null
		recoveryKeys.clear()
		onRecover = null
		reportedContent.clear()
		reportContentFailureToThrow = null
		ignoredUsers.clear()
		ignoreActions.clear()
		afterIgnoreWrite = null
		ignoreUserFailureToThrow = null
		ignoredUsersFailureToThrow = null
		timelineFailureToThrow = null
		onRoomMembersContinuation = null
		onSessionConstruct = null
		onSessionRead = null
		onLogin = null
		onDispose = null
		lastServerName = null
		inMemoryStoreCalled = false
		sqliteStoreCalled = false
		homeserverUrlToReturn = "https://matrix.example.org"
		failureToThrow = null
		failAsynchronously = false
		suspendAsynchronously = false
		buildRequiresDispatcher = false
		asyncDelayMs = 0L
		buildCallCount = 0
		clientCloseCount = 0
		builderCloseCount = 0
		storeBuilderCloseCount = 0
		lastHomeserverUrl = null
		lastSqliteDataPath = null
		lastSqliteCachePath = null
		lastPassphrase = null
		loginCallCount = 0
		restoreSessionCallCount = 0
		loginException = null
		restoreSessionException = null
		logoutCallCount = 0
		tokenRefreshCallCount = 0
		lastSessionDelegate = null
		lastBuiltClient = null
		roomsToReturn = emptyList()
		roomCloseCount = 0
		joinCalls = 0
		joinFails = false
		onJoin = null
		createRoomCalls = 0
		lastCreateRoomParameters = null
		createRoomFails = false
		createRoomError = null
		createRoomCustom = null
		onCreateRoomContinuation = null
		roomIdToReturnOnCreate = "!created:example.org"
		leaveCalls = 0
		leaveFails = false
		closedRoomHandles.clear()
		timelineCallCount = 0
		timelineSuspendAsynchronously = false
		timelineDelayMs = 0L
		listenerAddCount = 0
		listenerRegistrationSuspendAsynchronously = false
		listenerRegistrationDelayMs = 0L
		timelineUpdateDelayMs = 0L
		timelineDiffsToReturn = emptyList()
		timelineDiffsAfterPagination = null
		timelinePaginationSnapshots.clear()
		paginationCallCount = 0
		paginationRequestedEventCounts.clear()
		timelineOperationOrder.clear()
		paginationHitTimelineStart = false
		paginationFailureToThrow = null
		timelineCloseCount = 0
		activeTimelineListeners.clear()
		activeTypingListeners.clear()
		typingListenerAddCount = 0
		onTaskCancel = null
		taskCancelCount = 0
		taskCloseCount = 0
		timelineDiffDestroyCount = 0
		timelineItemCloseCount = 0
		eventTimelineItemDestroyCount = 0
		messageContentDestroyCount = 0
		otherContentDestroyCount = 0
		replyUnavailable = false
		inReplyToDetailsDestroyCount = 0
		createMessageContentCallCount = 0
		lastCreatedMessageType = null
		sendCallCount = 0
		lastSentContent = null
		lastReplyToEventId = null
		sendFailureToThrow = null
		eventItemsById = emptyMap()
		editCallCount = 0
		lastEditedEventId = null
		lastEditedContent = null
		editFailureToThrow = null
		currentUserId = null
		toggleReactionCallCount = 0
		lastReactionEventId = null
		lastReactionKey = null
		toggleReactionFailureToThrow = null
		onToggleReaction = null
		toggleReactionSuspendAsynchronously = false
		toggleReactionCancellable = true
		toggleReactionCancelled = false
		onToggleReactionContinuation = null
		sendSuspendAsynchronously = false
		sendDelayMs = 0L
		roomMessageEventContentCloseCount = 0
		sendHandleCloseCount = 0
		encryptionState = EncryptionState.NOT_ENCRYPTED
		onImageJoined = null
		joinFinished = java.util.concurrent.CountDownLatch(1)
		imageCancelCount = 0
		sendFileCallCount = 0
		lastSendFileParams = null
		lastSendFileInfo = null
		fileInfoDestroyCount = 0
		sendImageCallCount = 0
		lastSendImageParams = null
		lastSendImageThumbnailSource = null
		lastSendImageInfo = null
		imageInfoDestroyCount = 0
		joinCallCount = 0
		joinFailureToThrow = null
		joinSuspendAsynchronously = false
		joinDelayMs = 0L
		sendAttachmentJoinHandleCloseCount = 0
		markAsReadCallCount = 0
		typingCalls.clear()
		typingOperation = {}
		markedUnreadRooms.clear()
		markAsReadFailingRooms.clear()
		favouriteRooms.clear()
		unreadMentions.clear()
		favouriteWrites.clear()
		favouriteFailureToThrow = null
		favouriteSyncDelayed = false
		lastMarkAsReadRoomId = null
		lastMarkAsReadReceiptType = null
		markAsReadFailureToThrow = null
	}
}

// Server state survives client recreation, unlike local UI state.
enum class RoomNotificationMode { MUTE, ALL_MESSAGES, MENTIONS_AND_KEYWORDS_ONLY }
data class RoomNotificationSettings(val mode: RoomNotificationMode, val isDefault: Boolean)
class NotificationSettings : AutoCloseable {
	companion object {
		val modes = mutableMapOf<String, RoomNotificationMode>()
		var failUpdate = false
		var ignoreUpdate = false
	}

	@Suppress("UNUSED_PARAMETER")
	suspend fun getRoomNotificationSettings(roomId: String, encrypted: Boolean, direct: Boolean) =
		RoomNotificationSettings(modes[roomId] ?: RoomNotificationMode.ALL_MESSAGES, false)
	suspend fun setRoomNotificationMode(roomId: String, mode: RoomNotificationMode) {
		check(!failUpdate)
		if (!ignoreUpdate) modes[roomId] = mode
	}

	@Suppress("UNUSED_PARAMETER")
	suspend fun unmuteRoom(roomId: String, encrypted: Boolean, direct: Boolean) {
		setRoomNotificationMode(roomId, RoomNotificationMode.ALL_MESSAGES)
	}
	override fun close() {}
}
