package org.briarproject.briar.android.connector

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface.BUTTON_NEGATIVE
import android.content.DialogInterface.BUTTON_POSITIVE
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.os.Looper
import androidx.fragment.app.FragmentController
import androidx.savedstate.SavedStateRegistryController
import org.briarproject.bramble.api.account.AccountManager
import org.briarproject.bramble.api.db.DatabaseConfig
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
import org.mockito.ArgumentMatchers.argThat
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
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
import java.io.File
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
		val type = ConnectorConversationActivity::class.java
		return Robolectric.buildActivity(type, intent).get().apply {
			setTheme(R.style.BriarTheme)
			setField(this, "connector", connector)
			setField(this, "threadId", "!room:example.org")
			setField(this, "threadTitle", "Garden")
		}
	}

	private fun confirm(
		activity: ConnectorConversationActivity,
		button: Int = BUTTON_POSITIVE,
		beforeButton: () -> Unit = {},
	) {
		val menu = RoboMenu(activity)
		activity.onCreateOptionsMenu(menu)
		// The pin action is added last.
		(menu.getItem(menu.size() - 1) as RoboMenuItem).click()
		beforeButton()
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
		assertTrue(alert.extras.toString() == intents.last().extras.toString())
	}

	@Test fun onlyASignedInConfirmationPins() {
		confirm(activity(), BUTTON_NEGATIVE)
		confirm(activity()) { `when`(connector.isAuthorized()).thenReturn(false) }
		val signedOut = activity()
		confirm(signedOut)
		assertNull(signedOut.activePinRoomDialog)
		shadowOf(manager).setIsRequestPinShortcutSupported(false)
		assertFalse(ConnectorRoomShortcut.request(app, "!room:example.org", "Garden"))
		assertTrue(manager.pinnedShortcuts.isEmpty())
	}

	@Test
	@Config(sdk = [25])
	fun oldLaunchersAreUnsupported() {
		assertFalse(ConnectorRoomShortcut.isSupported(app))
		assertFalse(ConnectorRoomShortcut.request(app, "!room:example.org", "Garden"))
	}

	private fun openShortcut(edit: Intent.() -> Unit = {}): String? {
		val intent = createMatrixRoomNotificationIntent(app, "!room:example.org", "Garden").apply(edit)
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent).get()
		val source = intent.getStringExtra(ConnectorConversationActivity.SOURCE_ID)
		setField(activity, "connector", connector.takeIf { source == ConnectorSources.MATRIX_ID })
		setField(activity, "threadId", intent.getStringExtra("connector.THREAD_ID").orEmpty())
		activity.ioExecutor = Executor { it.run() }
		val flag = ClassParameter.from(Boolean::class.javaPrimitiveType, false)
		val initial = ClassParameter.from(Boolean::class.javaPrimitiveType, true)
		callInstanceMethod<Unit>(activity, "loadMessages", flag, initial)
		shadowOf(Looper.getMainLooper()).idle()
		assertTrue(activity.isFinishing)
		return shadowOf(activity).nextStartedActivity?.component?.className
	}

	@Test fun unopenableShortcutsFallBackToInbox() {
		val inbox = NavDrawerActivity::class.java.name
		assertEquals(inbox, openShortcut { putExtra(ConnectorConversationActivity.THREAD_ID, 7) })
		assertEquals(inbox, openShortcut { removeExtra(ConnectorConversationActivity.SOURCE_ID) })
		`when`(connector.getRecentMessageReadResult(anyString(), anyInt()))
			.thenReturn(ConnectorMessageReadResult.LoadFailed) // A left room.
		assertEquals(inbox, openShortcut())
		`when`(connector.isAuthorized()).thenReturn(false)
		assertEquals(inbox, openShortcut())
	}

	@Test fun repinRenamesAndSignOutOrDeletionDisables() {
		val mocked = mock(ShortcutManager::class.java)
		`when`(mocked.isRequestPinShortcutSupported).thenReturn(true)
		val context = object : ContextWrapper(app) {
			override fun getApplicationContext(): Context = this
			override fun getSystemService(name: String): Any? =
				if (name == SHORTCUT_SERVICE) mocked else super.getSystemService(name)
		}
		ConnectorRoomShortcut.request(context, "!room:example.org", "Orchard")
		verify(mocked).updateShortcuts(argThat { it.single().shortLabel == "Orchard" })
		val pinned = ShortcutInfo.Builder(app, "matrix-room:!room:example.org")
			.setShortLabel("Orchard").setIntent(Intent(Intent.ACTION_VIEW)).build()
		`when`(mocked.pinnedShortcuts).thenReturn(listOf(pinned))
		ConnectorRoomShortcut.disableAll(context)
		verify(mocked).disableShortcuts(listOf(pinned.id), "Signed out of Matrix")
		val config = mock(DatabaseConfig::class.java) { File(app.filesDir, "db") }
		val application = mock(Application::class.java)
		`when`(application.applicationContext).thenReturn(context)
		val prefs = app.getSharedPreferences("test", 0)
		val type = Class.forName("org.briarproject.bramble.account.BriarAccountManager")
		val constructor = type.declaredConstructors.single().apply { isAccessible = true }
		(constructor.newInstance(config, null, null, prefs, application) as AccountManager)
			.deleteAccount()
		verify(mocked).updateShortcuts(
			argThat {
				it.single().shortLabel == "Shortcut removed" &&
					it.single().intent?.extras == null
			},
		)
		verify(mocked).disableShortcuts(listOf(pinned.id), "Shortcut removed")
	}

	@Test fun lockedLaunchAsksToUnlock() {
		val intent = createMatrixRoomNotificationIntent(app, "!room:example.org", "Garden")
		val activity = activity(intent)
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
