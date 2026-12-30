package org.briarproject.briar.android.connector

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build.VERSION.SDK_INT
import android.os.PersistableBundle
import androidx.annotation.RequiresApi
import org.briarproject.briar.BuildConfig
import org.briarproject.briar.R
import org.briarproject.briar.android.contact.MATRIX_ROOM_ACTION_PREFIX
import org.briarproject.briar.android.contact.createMatrixRoomNotificationIntent
import org.briarproject.briar.android.navdrawer.NavDrawerActivity
import java.util.UUID

/**
 * Pinned home screen shortcuts for Matrix rooms. Only API 26+ is supported: older launchers start
 * the intent themselves, which cannot reach the unexported conversation, and cannot be disabled.
 */
internal object ConnectorRoomShortcut {

	fun isSupported(context: Context): Boolean = SDK_INT >= 26 &&
		try {
			manager(context)?.isRequestPinShortcutSupported == true
		} catch (e: RuntimeException) {
			false
		}

	/** Returns false if the launcher could not be asked. */
	fun request(context: Context, threadId: String, name: String): Boolean {
		if (SDK_INT < 26 || !isSupported(context)) return false
		return try {
			requestPin(context, threadId, name)
		} catch (e: RuntimeException) {
			// Thrown if the app is not in the foreground or the system user is locked.
			false
		}
	}

	@RequiresApi(26)
	private fun requestPin(context: Context, threadId: String, name: String): Boolean {
		val manager = manager(context) ?: return false
		val id = "$MATRIX_ROOM_ACTION_PREFIX$threadId"
		val shortcut = buildRoom(context, threadId, name)
		val callback = if (SDK_INT >= 29 && BuildConfig.MATRIX_CONNECTOR_ENABLED) {
			PendingIntent.getBroadcast(
				context,
				0,
				Intent(context, RoomPinnedReceiver::class.java),
				PendingIntent.FLAG_IMMUTABLE,
			).intentSender
		} else {
			null
		}
		// Pinning again does not refresh an existing shortcut's name.
		manager.enableShortcuts(listOf(id))
		manager.updateShortcuts(listOf(shortcut))
		return manager.requestPinShortcut(shortcut, callback)
	}

	@RequiresApi(26)
	private fun buildRoom(context: Context, threadId: String, name: String): ShortcutInfo {
		val id = "$MATRIX_ROOM_ACTION_PREFIX$threadId"
		val inbox = Intent(context, NavDrawerActivity::class.java).apply {
			action = Intent.ACTION_VIEW
			flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
		}
		return ShortcutInfo.Builder(context, id)
			.setShortLabel(name)
			.apply {
				if (SDK_INT >= 29 && BuildConfig.MATRIX_CONNECTOR_ENABLED) {
					setCategories(setOf(SHARE_CATEGORY))
				}
			}
			.setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher_round))
			// The same back stack and room intent as a room alert.
			.setIntents(arrayOf(inbox, createMatrixRoomNotificationIntent(context, threadId, name)))
			.setExtras(PersistableBundle().apply { putString(EPOCH, currentEpoch(context)) })
			.build()
	}

	private const val SHARE_CATEGORY = "org.briarproject.briar.MATRIX_ROOM"
	private const val EPOCH = "sign_out_epoch"

	// Not cleared by account deletion, and holds nothing but a random value.
	private fun epochPrefs(context: Context) =
		context.getSharedPreferences("matrix_room_shortcuts", Context.MODE_PRIVATE)

	private fun currentEpoch(context: Context): String =
		epochPrefs(context).getString(EPOCH, "").orEmpty()

	/** False for a pin requested before the last sign-out, however late the launcher accepted it. */
	@RequiresApi(26)
	private fun isCurrent(context: Context, pin: ShortcutInfo): Boolean =
		pin.extras?.getString(EPOCH).orEmpty() == currentEpoch(context)

	// Android reports successful pins but does not notify publishers when a pin is removed.
	@JvmStatic
	fun refreshShareTargets(context: Context): Unit = synchronized(this) {
		// Hold the same lock as sign-out from the pin snapshot through publication.
		if (SDK_INT < 29 || !BuildConfig.MATRIX_CONNECTOR_ENABLED) return
		try {
			val manager = manager(context) ?: return
			val dynamic = manager.dynamicShortcuts
			val rooms = dynamic.filter { it.id.startsWith(MATRIX_ROOM_ACTION_PREFIX) }
			val capacity = manager.maxShortcutCountPerActivity - (dynamic.size - rooms.size)
			val (current, outdated) = manager.pinnedShortcuts
				.filter { it.isEnabled && it.id.startsWith(MATRIX_ROOM_ACTION_PREFIX) }
				.partition { isCurrent(context, it) }
			if (outdated.isNotEmpty()) {
				val message = context.getString(R.string.connector_shortcut_signed_out)
				manager.disableShortcuts(outdated.map { it.id }, message)
			}
			val pins = current.filter { !it.shortLabel.isNullOrBlank() }
				.sortedByDescending { pin -> rooms.any { it.id == pin.id } }
				.take(capacity.coerceAtLeast(0))
			val stale = rooms.map { it.id } - pins.map { it.id }.toSet()
			if (stale.isNotEmpty()) manager.removeDynamicShortcuts(stale)
			val additions = pins.filter { pin ->
				rooms.none { it.id == pin.id && it.categories?.contains(SHARE_CATEGORY) == true }
			}.map { pin ->
				buildRoom(context, pin.id.removePrefix(MATRIX_ROOM_ACTION_PREFIX), pin.shortLabel.toString())
			}
			if (additions.isNotEmpty()) manager.addDynamicShortcuts(additions)
		} catch (e: RuntimeException) {
			// A locked user or throttled shortcut service can retry on the next start.
		}
	}

	fun sharedRoom(context: Context, intent: Intent): String? {
		if (SDK_INT < 29 || !BuildConfig.MATRIX_CONNECTOR_ENABLED) return null
		val id = intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID) ?: return null
		if (!id.startsWith(MATRIX_ROOM_ACTION_PREFIX)) return null
		return try {
			manager(context)?.pinnedShortcuts
				?.firstOrNull { it.isEnabled && it.id == id && isCurrent(context, it) }
				?.id?.removePrefix(MATRIX_ROOM_ACTION_PREFIX)?.takeIf { it.isNotBlank() }
		} catch (e: RuntimeException) {
			null
		}
	}

	/** Disables every pinned room shortcut, so none outlives the Matrix session. */
	fun disableAll(context: Context, message: Int = R.string.connector_shortcut_signed_out): Unit =
		synchronized(this) {
			if (SDK_INT < 26) return
			try {
				// Outdates pin requests the launcher has not confirmed yet.
				epochPrefs(context).edit().putString(EPOCH, UUID.randomUUID().toString()).commit()
				val manager = manager(context) ?: return
				val ids = pinnedRooms(manager)
				if (ids.isNotEmpty()) manager.disableShortcuts(ids, context.getString(message))
				if (SDK_INT >= 29) {
					val published = manager.dynamicShortcuts.map { it.id }
						.filter { it.startsWith(MATRIX_ROOM_ACTION_PREFIX) }
					if (published.isNotEmpty()) manager.removeDynamicShortcuts(published)
				}
			} catch (e: RuntimeException) {
				// Must not fail the sign-out; the room itself still requires a signed-in session.
			}
		}

	/** For account deletion: the launcher must not keep a room's name, so replace it first. */
	@JvmStatic
	fun removeAll(context: Context) {
		if (SDK_INT < 26) return
		try {
			val manager = manager(context) ?: return
			val ids = pinnedRooms(manager)
			// Disabled shortcuts are enabled first so that they can be updated too.
			manager.enableShortcuts(ids)
			val inbox = Intent(context, NavDrawerActivity::class.java).setAction(Intent.ACTION_VIEW)
			val label = context.getString(R.string.connector_shortcut_removed)
			manager.updateShortcuts(
				ids.map { ShortcutInfo.Builder(context, it).setShortLabel(label).setIntent(inbox).build() },
			)
		} catch (e: RuntimeException) {
			// Must not stop the account deletion.
		}
		disableAll(context, R.string.connector_shortcut_removed)
	}

	@RequiresApi(26)
	private fun pinnedRooms(manager: ShortcutManager): List<String> =
		manager.pinnedShortcuts.map { it.id }.filter { it.startsWith(MATRIX_ROOM_ACTION_PREFIX) }

	@RequiresApi(26)
	private fun manager(context: Context): ShortcutManager? =
		context.getSystemService(ShortcutManager::class.java)
}

class RoomPinnedReceiver : BroadcastReceiver() {
	override fun onReceive(context: Context, intent: Intent) {
		ConnectorRoomShortcut.refreshShareTargets(context)
	}
}
