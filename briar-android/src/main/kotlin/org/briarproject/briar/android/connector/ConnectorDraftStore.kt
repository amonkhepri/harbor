package org.briarproject.briar.android.connector

import android.content.Context
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-memory store for room-qualified text drafts across conversation navigation (MX-049).
 * Preserves unsent text drafts per (sourceId, threadId), each with its selected reply (MX-278),
 * without disk persistence.
 */
internal object ConnectorDraftStore {

	private data class Key(val sourceId: String, val threadId: String)

	private val drafts = ConcurrentHashMap<Key, String>()
	private val replies = ConcurrentHashMap<Key, ConnectorReplyTarget>()
	private val sends = AtomicInteger()
	private val clearedAt = ConcurrentHashMap<String, Int>()
	private val restored = ConcurrentHashMap<Key, Pair<String, Int>>()
	private val restoreListeners = CopyOnWriteArraySet<(String?) -> Unit>()

	/** [listener] gets the replaced draft after unsent text was put back, on that thread. */
	fun addRestoreListener(listener: (String?) -> Unit) {
		restoreListeners.add(listener)
	}

	fun removeRestoreListener(listener: (String?) -> Unit) {
		restoreListeners.remove(listener)
	}

	/** Text merged into a room draft. Open composers must merge it too, or they save over it. */
	class Unsent(
		val sourceId: String,
		val threadId: String,
		val text: String,
		val first: Boolean,
		val reply: ConnectorReplyTarget? = null,
	)

	val mergeListeners = CopyOnWriteArraySet<(Unsent) -> Unit>()
	private val appendedAt = ConcurrentHashMap<Key, Int>()

	/*
	 * Merge rule for alert replies: every alert reply is added once, after the room's text. A
	 * composer send that fails after such a reply was added goes once, before that text.
	 */
	@Synchronized
	fun appendUnsentDraft(sourceId: String, threadId: String, text: String, send: Int) {
		if (send < lastClear(sourceId)) return
		val key = Key(sourceId, threadId)
		drafts[key] = drafts[key]?.let { "$it\n$text" } ?: text
		appendedAt[key] = nextSend()
		mergeListeners.forEach { it(Unsent(sourceId, threadId, text, false)) }
	}

	fun getDraft(sourceId: String?, threadId: String?): String? {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty()) return null
		return drafts[Key(sourceId, threadId)]
	}

	fun hasDrafts(sourceId: String): Boolean = drafts.keys.any { it.sourceId == sourceId }

	fun setDraft(sourceId: String?, threadId: String?, draft: String?) {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty()) return
		val key = Key(sourceId, threadId)
		if (draft.isNullOrEmpty()) {
			drafts.remove(key)
			replies.remove(key)
		} else {
			drafts[key] = draft
		}
	}

	fun getReply(sourceId: String?, threadId: String?): ConnectorReplyTarget? {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty()) return null
		return replies[Key(sourceId, threadId)]
	}

	/** Keeps [reply] only alongside a text draft, so set the draft first. */
	fun setReply(sourceId: String?, threadId: String?, reply: ConnectorReplyTarget?) {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty()) return
		val key = Key(sourceId, threadId)
		if (reply == null || !drafts.containsKey(key)) {
			replies.remove(key)
		} else {
			replies[key] = reply
		}
	}

	fun clearDraft(sourceId: String?, threadId: String?) {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty()) return
		val key = Key(sourceId, threadId)
		drafts.remove(key)
		replies.remove(key)
	}

	/** Numbers a send, ordering it against other sends and [clearSource]. */
	fun nextSend(): Int = sends.incrementAndGet()

	fun lastClear(sourceId: String?): Int = sourceId?.let { clearedAt[it] } ?: 0

	/**
	 * Puts unsent text over nothing or an older send's restored text, never a typed draft. If an
	 * alert reply was added since [send], the text goes before the draft instead.
	 */
	@Synchronized
	fun restoreUnsentDraft(
		sourceId: String?,
		threadId: String?,
		draft: String,
		send: Int,
		reply: ConnectorReplyTarget? = null,
	) {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty() || draft.isEmpty()) return
		if (send < lastClear(sourceId)) return
		val key = Key(sourceId, threadId)
		val current = drafts[key]
		if (current != null && send < (appendedAt[key] ?: 0)) {
			drafts[key] = "$draft\n$current"
			if (!replies.containsKey(key)) setReply(sourceId, threadId, reply)
			mergeListeners.forEach { it(Unsent(sourceId, threadId, draft, true, reply)) }
			return
		}
		val (text, from) = restored[key] ?: (null to 0)
		if (current != null && (current != text || send < from)) return
		drafts[key] = draft
		restored[key] = draft to send
		setReply(sourceId, threadId, reply)
		restoreListeners.forEach { it(current) }
	}

	// Only the account generation survives process death. Send ordering stays in memory.
	private fun generations(context: Context) =
		context.getSharedPreferences("connectorAccountGenerations", Context.MODE_PRIVATE)

	fun generation(context: Context, sourceId: String?): Long =
		if (sourceId == null) 0L else generations(context).getLong(sourceId, 0L)

	@Synchronized
	fun clearSource(sourceId: String?, context: Context? = null) {
		if (sourceId.isNullOrEmpty()) return
		if (context != null) {
			val next = generation(context, sourceId) + 1
			generations(context).edit().putLong(sourceId, next).commit()
		}
		clearedAt[sourceId] = nextSend()
		restored.keys.removeAll { it.sourceId == sourceId }
		appendedAt.keys.removeAll { it.sourceId == sourceId }
		replies.keys.removeAll { it.sourceId == sourceId }
		val iterator = drafts.entries.iterator()
		while (iterator.hasNext()) {
			if (iterator.next().key.sourceId == sourceId) {
				iterator.remove()
			}
		}
	}

	fun clearAll() {
		drafts.clear()
		replies.clear()
		restored.clear()
		appendedAt.clear()
	}
}
