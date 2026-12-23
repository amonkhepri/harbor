package org.briarproject.briar.android.connector

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger

/**
 * In-memory store for room-qualified text drafts across conversation navigation (MX-049).
 * Preserves unsent text drafts per (sourceId, threadId) without disk persistence.
 */
internal object ConnectorDraftStore {

	private data class Key(val sourceId: String, val threadId: String)

	private val drafts = ConcurrentHashMap<Key, String>()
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

	fun getDraft(sourceId: String?, threadId: String?): String? {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty()) return null
		return drafts[Key(sourceId, threadId)]
	}

	fun setDraft(sourceId: String?, threadId: String?, draft: String?) {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty()) return
		val key = Key(sourceId, threadId)
		if (draft.isNullOrEmpty()) {
			drafts.remove(key)
		} else {
			drafts[key] = draft
		}
	}

	fun clearDraft(sourceId: String?, threadId: String?) {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty()) return
		drafts.remove(Key(sourceId, threadId))
	}

	/** Numbers a send, ordering it against other sends and [clearSource]. */
	fun nextSend(): Int = sends.incrementAndGet()

	/** Puts unsent text over nothing or an older send's restored text, never a typed draft. */
	@Synchronized
	fun restoreUnsentDraft(sourceId: String?, threadId: String?, draft: String, send: Int) {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty() || draft.isEmpty()) return
		if (send < (clearedAt[sourceId] ?: 0)) return
		val key = Key(sourceId, threadId)
		val current = drafts[key]
		val (text, from) = restored[key] ?: (null to 0)
		if (current != null && (current != text || send < from)) return
		drafts[key] = draft
		restored[key] = draft to send
		restoreListeners.forEach { it(current) }
	}

	@Synchronized
	fun clearSource(sourceId: String?) {
		if (sourceId.isNullOrEmpty()) return
		clearedAt[sourceId] = nextSend()
		restored.keys.removeAll { it.sourceId == sourceId }
		val iterator = drafts.entries.iterator()
		while (iterator.hasNext()) {
			if (iterator.next().key.sourceId == sourceId) {
				iterator.remove()
			}
		}
	}

	fun clearAll() {
		drafts.clear()
		restored.clear()
	}
}
