package org.briarproject.briar.discord

/** Owns a lazily created offline collaborator until the gate is closed. */
class DiscordConnectorGate<T : Any>(
	private val enabled: Boolean = false,
	private val factory: () -> T,
	private val cleanup: (T) -> Unit = {},
) : AutoCloseable {
	private var closed = false
	private var instance: T? = null

	@Synchronized
	fun acquire(): T? {
		if (!enabled || closed) return null
		return instance ?: factory().also { instance = it }
	}

	@Synchronized
	fun <R> withActive(operation: (T) -> R): R? = acquire()?.let(operation)

	@Synchronized
	override fun close() {
		if (closed) return
		closed = true
		val active = instance
		instance = null
		if (active != null) cleanup(active)
	}
}
