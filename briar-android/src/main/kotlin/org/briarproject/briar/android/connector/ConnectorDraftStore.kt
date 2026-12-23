package org.briarproject.briar.android.connector

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/**
 * In-memory store for room-qualified text drafts across conversation navigation (MX-049).
 * Preserves unsent text drafts per (sourceId, threadId) without disk persistence.
 */
internal object ConnectorDraftStore {

	private data class Key(val sourceId: String, val threadId: String)

	private val drafts = ConcurrentHashMap<Key, String>()
	private val generations = ConcurrentHashMap<String, Int>()
	private val restoreListeners = CopyOnWriteArraySet<() -> Unit>()

	/** [listener] runs after unsent text was put back, on the thread that restored it. */
	fun addRestoreListener(listener: () -> Unit) {
		restoreListeners.add(listener)
	}

	fun removeRestoreListener(listener: () -> Unit) {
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

	/** Changes whenever [clearSource] drops a source's drafts, e.g. on sign-out. */
	fun sourceGeneration(sourceId: String?): Int = sourceId?.let { generations[it] } ?: 0

	/** Puts unsent text back unless a newer draft exists or the source was cleared since. */
	@Synchronized
	fun restoreUnsentDraft(sourceId: String?, threadId: String?, draft: String, generation: Int) {
		if (sourceId.isNullOrEmpty() || threadId.isNullOrEmpty() || draft.isEmpty()) return
		if (sourceGeneration(sourceId) != generation) return
		if (drafts.putIfAbsent(Key(sourceId, threadId), draft) == null) {
			restoreListeners.forEach { it() }
		}
	}

	@Synchronized
	fun clearSource(sourceId: String?) {
		if (sourceId.isNullOrEmpty()) return
		generations[sourceId] = sourceGeneration(sourceId) + 1
		val iterator = drafts.entries.iterator()
		while (iterator.hasNext()) {
			if (iterator.next().key.sourceId == sourceId) {
				iterator.remove()
			}
		}
	}

	fun clearAll() {
		drafts.clear()
	}
}
