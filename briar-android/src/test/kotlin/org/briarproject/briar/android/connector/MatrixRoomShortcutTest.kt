package org.briarproject.briar.android.connector

import android.app.Application
import android.content.DialogInterface.BUTTON_NEGATIVE
import android.content.DialogInterface.BUTTON_POSITIVE
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.os.Looper
import androidx.fragment.app.FragmentController
import androidx.savedstate.SavedStateRegistryController
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.account.UnlockActivity
import org.briarproject.briar.android.contact.createMatrixRoomNotificationIntent
import org.briarproject.briar.android.controller.BriarController
import org.briarproject.briar.android.navdrawer.NavDrawerActivity
import org.briarproject.briar.api.android.LockManager
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.fakes.RoboMenu
import org.robolectric.fakes.RoboMenuItem
import org.robolectric.util.ReflectionHelpers.ClassParameter
import org.robolectric.util.ReflectionHelpers.callInstanceMethod
import org.robolectric.util.ReflectionHelpers.getField
import org.robolectric.util.ReflectionHelpers.setField
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class MatrixRoomShortcutTest {
	private val app = RuntimeEnvironment.getApplication()
	private val manager = app.getSystemService(ShortcutManager::class.java)
	private val connector = mock(ReadOnlyConnector::class.java)

	@Before
	fun setUp() {
		Localizer.initialize(app.getSharedPreferences("test", 0))
		`when`(connector.source).thenReturn(ConnectorSources.MATRIX)
		`when`(connector.isEnabled()).thenReturn(true)
		`when`(connector.isAuthorized()).thenReturn(true)
	}

	private fun activity(intent: Intent? = null): ConnectorConversationActivity {
		val controller = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		return controller.get().apply {
			setTheme(R.style.BriarTheme)
			setField(this, "connector", connector)
			setField(this, "threadId", "!room:example.org")
			setField(this, "threadTitle", "Garden")
		}
	}

	private fun confirm(activity: ConnectorConversationActivity, button: Int = BUTTON_POSITIVE) {
		val menu = RoboMenu(activity)
		activity.onCreateOptionsMenu(menu)
		val label = activity.getString(R.string.connector_pin_room)
		val item = (0 until menu.size()).map(menu::getItem).single { it.title == label }
		(item as RoboMenuItem).click()
		activity.activePinRoomDialog?.getButton(button)?.performClick()
		shadowOf(Looper.getMainLooper()).idle()
	}

	@Test fun confirmationPinsRoomWithAlertRoutingAndRoomName() {
		confirm(activity())

		val shortcut = manager.pinnedShortcuts.single()
		assertEquals("Garden", shortcut.shortLabel.toString())
		val intents = shortcut.intents!!
		assertEquals(NavDrawerActivity::class.java.name, intents.first().component?.className)
		val alert = createMatrixRoomNotificationIntent(app, "!room:example.org", "Garden")
		assertTrue(alert.filterEquals(intents.last()))
		assertEquals(
			alert.getStringExtra(ConnectorConversationActivity.THREAD_ID),
			intents.last().getStringExtra(ConnectorConversationActivity.THREAD_ID),
		)
	}

	@Test fun cancelPinsNothing() {
		confirm(activity(), BUTTON_NEGATIVE)
		assertTrue(manager.pinnedShortcuts.isEmpty())
	}

	@Test fun signedOutOffersNothing() {
		`when`(connector.isAuthorized()).thenReturn(false)
		val activity = activity()
		confirm(activity)
		assertNull(activity.activePinRoomDialog)
		assertTrue(manager.pinnedShortcuts.isEmpty())
	}

	@Test fun signOutWhileConfirmingPinsNothing() {
		val activity = activity()
		val menu = RoboMenu(activity)
		activity.onCreateOptionsMenu(menu)
		(menu.getItem(menu.size() - 1) as RoboMenuItem).click()
		`when`(connector.isAuthorized()).thenReturn(false)
		activity.activePinRoomDialog!!.getButton(BUTTON_POSITIVE).performClick()
		shadowOf(Looper.getMainLooper()).idle()
		assertTrue(manager.pinnedShortcuts.isEmpty())
	}

	@Test
	@Config(sdk = [25])
	fun oldLaunchersAreUnsupported() {
		assertFalse(ConnectorRoomShortcut.isSupported(app))
		assertFalse(ConnectorRoomShortcut.request(app, "!room:example.org", "Garden"))
		ConnectorRoomShortcut.disableAll(app)
	}

	@Test fun unsupportedLauncherIsNotAsked() {
		shadowOf(manager).setIsRequestPinShortcutSupported(false)
		assertFalse(ConnectorRoomShortcut.request(app, "!room:example.org", "Garden"))
		assertTrue(manager.pinnedShortcuts.isEmpty())
	}

	@Test fun signOutDisablesPinnedRoom() {
		ConnectorRoomShortcut.request(app, "!room:example.org", "Garden")
		ConnectorRoomShortcut.disableAll(app)
		// This Robolectric shadow moves disabled shortcuts aside without clearing isEnabled.
		val disabled = getField<Map<String, ShortcutInfo>>(shadowOf(manager), "disabledPinnedShortcuts")
		assertEquals(setOf("matrix-room:!room:example.org"), disabled.keys)
	}

	/** Runs the first load of a room opened by a shortcut and returns where it went. */
	private fun openShortcut(edit: Intent.() -> Unit = {}): String? {
		val intent = createMatrixRoomNotificationIntent(app, "!room:example.org", "Garden")
		intent.edit()
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).get()
		val source = intent.getStringExtra(ConnectorConversationActivity.SOURCE_ID)
		setField(activity, "connector", connector.takeIf { source == ConnectorSources.MATRIX_ID })
		val thread = intent.getStringExtra(ConnectorConversationActivity.THREAD_ID).orEmpty()
		setField(activity, "threadId", thread)
		activity.ioExecutor = Executor { it.run() }
		val flag = ClassParameter.from(Boolean::class.javaPrimitiveType, false)
		val initial = ClassParameter.from(Boolean::class.javaPrimitiveType, true)
		callInstanceMethod<Unit>(activity, "loadMessages", flag, initial)
		shadowOf(Looper.getMainLooper()).idle()
		assertTrue(activity.isFinishing)
		return shadowOf(activity).nextStartedActivity?.component?.className
	}

	@Test fun leftRoomFallsBackToInbox() {
		`when`(connector.getRecentMessageReadResult(anyString(), anyInt()))
			.thenReturn(ConnectorMessageReadResult.LoadFailed)
		assertEquals(NavDrawerActivity::class.java.name, openShortcut())
	}

	@Test fun signedOutLaunchFallsBackToInbox() {
		`when`(connector.isAuthorized()).thenReturn(false)
		assertEquals(NavDrawerActivity::class.java.name, openShortcut())
	}

	@Test fun malformedExtrasFallBackToInbox() {
		val inbox = NavDrawerActivity::class.java.name
		assertEquals(inbox, openShortcut { putExtra(ConnectorConversationActivity.THREAD_ID, 7) })
		assertEquals(inbox, openShortcut { removeExtra(ConnectorConversationActivity.SOURCE_ID) })
	}

	@Test fun lockedLaunchAsksToUnlock() {
		val intent = createMatrixRoomNotificationIntent(app, "!room:example.org", "Garden")
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).get()
		activity.setTheme(R.style.BriarTheme)
		val lock = mock(LockManager::class.java)
		`when`(lock.isLocked).thenReturn(true)
		val account = mock(BriarController::class.java)
		`when`(account.accountSignedIn()).thenReturn(true)
		setField(activity, "lockManager", lock)
		setField(activity, "briarController", account)

		getField<SavedStateRegistryController>(activity, "mSavedStateRegistryController")
			.performRestore(null)
		getField<FragmentController>(activity, "mFragments").attachHost(null)

		callInstanceMethod<Unit>(activity, "onResume")

		val started = shadowOf(activity).nextStartedActivity
		assertEquals(UnlockActivity::class.java.name, started.component?.className)
	}
}
