package org.briarproject.briar.android.connector

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.Localizer
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.android.connector.ConnectorForwardTargetPicker.ForwardFilters
import org.briarproject.briar.api.connector.ConnectorMessage
import org.briarproject.briar.api.connector.ConnectorMessageReadResult
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorTextSender
import org.briarproject.briar.api.connector.ConnectorThread
import org.briarproject.briar.api.connector.ReadOnlyConnector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.Executor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = LifecycleApplication::class)
class MatrixForwardSecurityTest {

	@Test
	fun encryptedOnlyFiltersRoomsAcrossResetNoMatchesAndRotation() {
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		Localizer.initialize(app.getSharedPreferences("test", 0))
		var targets = listOf(
			room("!enc:a.org", "Sealed", true),
			room("!plain:b.org", "Plain", false),
			room("!unk:b.org", "Unknown", null),
		)
		val source = ConnectorMessage(
			ConnectorSources.MATRIX,
			"!src:a.org",
			"$1",
			1000,
			false,
			"Body",
			1L,
			ConnectorMessageType.TEXT,
		)
		val connector = object : ReadOnlyConnector, ConnectorTextSender {
			override val source = ConnectorSources.MATRIX
			override fun isEnabled() = true
			override fun isAuthorized() = true
			override fun getRecentThreads(limit: Int) = targets
			override fun getRecentMessageReadResult(threadId: String, limit: Int) =
				ConnectorMessageReadResult.Success(listOf(source))
			override fun sendText(threadId: String, text: String) = true
		}
		`when`(app.component.accountManager().hasDatabaseKey()).thenReturn(true)
		`when`(app.component.lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
		`when`(app.component.connectorRegistry().connectors).thenReturn(listOf(connector))
		`when`(app.component.ioExecutor()).thenReturn(Executor { it.run() })

		val first = open()
		first.get().onForwardMessageClicked(
			ConnectorConversationMessageItem(
				ConnectorSources.MATRIX,
				"!src:a.org",
				"$1",
				1000L,
				false,
				"Body",
				ConnectorMessageType.TEXT,
			),
		)
		ShadowLooper.idleMainLooper()
		val picker = assertPicker(first, ForwardFilters(), "3 of 3 rooms")

		picker.findViewById<CheckBox>(R.id.connectorForwardEncryptedOnly)!!.performClick()
		ShadowLooper.idleMainLooper()
		assertPicker(first, ForwardFilters(encryptedOnly = true), "1 of 3 rooms")
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		assertEquals("Sealed", list.adapter.getItem(0))

		picker.findViewById<Spinner>(R.id.connectorForwardServerFilter)!!.setSelection(2)
		ShadowLooper.idleMainLooper()
		assertPicker(first, ForwardFilters(server = "b.org", encryptedOnly = true), "0 of 3 rooms")
		assertFalse(list.adapter.isEnabled(0))
		list.performItemClick(list.adapter.getView(0, null, null), 0, 0L)
		picker.findViewById<EditText>(android.R.id.input)!!.onEditorAction(EditorInfo.IME_ACTION_DONE)
		assertSame(picker, first.get().getActiveForwardDialog())

		picker.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
		ShadowLooper.idleMainLooper()
		assertPicker(first, ForwardFilters(), "3 of 3 rooms")

		picker.findViewById<CheckBox>(R.id.connectorForwardEncryptedOnly)!!.performClick()
		ShadowLooper.idleMainLooper()
		val second = recreate(first)
		val secondPicker = assertPicker(second, ForwardFilters(encryptedOnly = true), "1 of 3 rooms")
		val secondList = secondPicker.findViewById<ListView>(android.R.id.list)!!
		secondList.performItemClick(secondList.adapter.getView(0, null, null), 0, 0L)
		ShadowLooper.idleMainLooper()

		val third = recreate(second)
		assertPicker(third, ForwardFilters(encryptedOnly = true), "1 of 3 rooms")

		targets = targets.drop(1)
		val fourth = recreate(third)
		val fourthPicker = assertPicker(fourth, ForwardFilters(encryptedOnly = true), "0 of 2 rooms")
		assertFalse(fourthPicker.findViewById<ListView>(android.R.id.list)!!.adapter.isEnabled(0))

		fourthPicker.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
		ShadowLooper.idleMainLooper()
		assertPicker(recreate(fourth), ForwardFilters(), "2 of 2 rooms")
	}

	@Test
	@Config(qualifiers = "w320dp-h568dp-port-mdpi")
	fun narrowLargeFontStacksEncryptedFilterWithoutSqueezingSearch() {
		val picker = openMeasuredPicker(width = 320, height = 568, fontScale = 2f)
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		val check = picker.findViewById<CheckBox>(R.id.connectorForwardEncryptedOnly)!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		assertTrue("search width was ${search.width}", search.width >= 200)
		assertEquals(search.width, check.width)
		assertTrue(check.top >= search.bottom)
		assertTrue("list height was ${list.height}", list.height > 0)
	}

	@Test
	@Config(qualifiers = "w731dp-h411dp-land-mdpi")
	fun landscapeSplitsSearchRowEvenlyAndKeepsRoomListUsable() {
		val picker = openMeasuredPicker(width = 731, height = 411, fontScale = 2f)
		val search = picker.findViewById<EditText>(android.R.id.input)!!
		val check = picker.findViewById<CheckBox>(R.id.connectorForwardEncryptedOnly)!!
		val list = picker.findViewById<ListView>(android.R.id.list)!!
		assertTrue("search width was ${search.width}", search.width >= 200)
		assertTrue("check=${check.left}, searchRight=${search.right}", check.left >= search.right)
		assertTrue(
			"search=${search.width}, check=${check.width}",
			kotlin.math.abs(search.width - check.width) <= 1,
		)
		assertTrue("list height was ${list.height}", list.height > 0)
	}

	private fun openMeasuredPicker(width: Int, height: Int, fontScale: Float): AlertDialog {
		val app = RuntimeEnvironment.getApplication()
		Localizer.initialize(app.getSharedPreferences("test", 0))
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		activity.resources.configuration.fontScale = fontScale
		activity.resources.displayMetrics.scaledDensity =
			activity.resources.displayMetrics.density * fontScale
		val targets = listOf(
			room("!da:a.org", "Direct", true, isDirect = true),
			room("!gb:b.org", "Group", false, isDirect = false),
			room("!ub:b.org", "Unknown", null, isDirect = false),
		)
		return ConnectorForwardTargetPicker.showTargetPickerDialog(activity, targets, {}).also {
			ShadowLooper.idleMainLooper()
			val decor = it.window!!.decorView
			decor.measure(
				View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
			)
			decor.layout(0, 0, width, height)
		}
	}

	private fun assertPicker(
		from: ActivityController<ConnectorConversationActivity>,
		filters: ForwardFilters,
		countText: String,
	): AlertDialog {
		val picker = from.get().getActiveForwardDialog()!!
		val check = picker.findViewById<CheckBox>(R.id.connectorForwardEncryptedOnly)!!
		assertEquals(filters.encryptedOnly, check.isChecked)
		val clear = picker.getButton(AlertDialog.BUTTON_NEUTRAL)
		assertEquals(if (filters == ForwardFilters()) View.GONE else View.VISIBLE, clear.visibility)
		assertEquals(filters, ConnectorForwardTargetPicker.currentFilters(picker))
		val count = picker.findViewById<TextView>(R.id.connectorForwardRoomCount)!!
		assertEquals(countText, count.text.toString())
		return picker
	}

	private fun open(state: Bundle? = null): ActivityController<ConnectorConversationActivity> =
		Robolectric.buildActivity(
			ConnectorConversationActivity::class.java,
			Intent(RuntimeEnvironment.getApplication(), ConnectorConversationActivity::class.java)
				.putExtra(ConnectorConversationActivity.SOURCE_ID, ConnectorSources.MATRIX_ID)
				.putExtra(ConnectorConversationActivity.THREAD_ID, "!src:a.org"),
		).also {
			it.get().setTheme(R.style.BriarTheme)
			it.create(state).start().resume().visible()
			ShadowLooper.idleMainLooper()
		}

	private fun recreate(
		from: ActivityController<ConnectorConversationActivity>,
	): ActivityController<ConnectorConversationActivity> {
		val saved = Bundle()
		from.saveInstanceState(saved).pause().stop().destroy()
		return open(saved)
	}

	private fun room(id: String, title: String, isEncrypted: Boolean?, isDirect: Boolean? = null) =
		ConnectorThread(
			ConnectorSources.MATRIX,
			id,
			title,
			1000,
			"latest",
			false,
			ConnectorMessageType.TEXT,
			isDirect = isDirect,
			isEncrypted = isEncrypted,
		)
}
