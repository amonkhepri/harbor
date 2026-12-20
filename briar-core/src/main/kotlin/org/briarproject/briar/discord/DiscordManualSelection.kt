package org.briarproject.briar.discord

/** Synthetic facts about a selected target; no lookup or delivery is performed. */
data class DiscordSelectionTarget(
	val id: String,
	val channelId: String?,
	val available: Boolean,
	val alreadyDelivered: Boolean,
)

/** A local decision based on caller-supplied facts, not verified Discord identity or consent. */
class DiscordManualSelection(
	enabled: Boolean = false,
	approvedChannelId: String? = null,
	private val boundUserId: String? = null,
) {
	private val channel = DiscordChannelContract(enabled, approvedChannelId)

	fun allows(
		userId: String?,
		disclosureAcknowledged: Boolean,
		target: DiscordSelectionTarget?,
	): Boolean {
		if (boundUserId.isNullOrBlank() || userId != boundUserId || !disclosureAcknowledged) {
			return false
		}
		if (target == null || target.id.isBlank() || !target.available || target.alreadyDelivered) {
			return false
		}
		return channel.filter(listOf(DiscordChannelMessage(target.channelId, target))).isNotEmpty()
	}
}
