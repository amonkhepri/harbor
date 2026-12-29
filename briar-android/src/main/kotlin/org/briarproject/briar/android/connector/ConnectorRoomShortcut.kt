package org.briarproject.briar.android.connector

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.os.Build.VERSION.SDK_INT
import androidx.annotation.RequiresApi
import org.briarproject.briar.R
import org.briarproject.briar.android.contact.MATRIX_ROOM_ACTION_PREFIX
import org.briarproject.briar.android.contact.createMatrixRoomNotificationIntent
import org.briarproject.briar.android.navdrawer.NavDrawerActivity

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
		val inbox = Intent(context, NavDrawerActivity::class.java).apply {
			action = Intent.ACTION_VIEW
			flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
		}
		val shortcut = ShortcutInfo.Builder(context, id)
			.setShortLabel(name)
			.setIcon(Icon.createWithResource(context, R.mipmap.ic_launcher_round))
			// The same back stack and room intent as a room alert.
			.setIntents(arrayOf(inbox, createMatrixRoomNotificationIntent(context, threadId, name)))
			.build()
		// A shortcut disabled by an earlier sign-out must be enabled before it is pinned again.
		manager.enableShortcuts(listOf(id))
		// Pinning again does not refresh an existing shortcut's name.
		manager.updateShortcuts(listOf(shortcut))
		return manager.requestPinShortcut(shortcut, null)
	}

	/** Disables every pinned room shortcut, so none outlives the Matrix session. */
	fun disableAll(context: Context, message: Int = R.string.connector_shortcut_signed_out) {
		if (SDK_INT < 26) return
		try {
			val manager = manager(context) ?: return
			val ids = pinnedRooms(manager)
			if (ids.isNotEmpty()) manager.disableShortcuts(ids, context.getString(message))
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
