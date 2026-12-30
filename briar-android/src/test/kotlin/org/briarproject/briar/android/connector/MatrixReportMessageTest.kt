package org.briarproject.briar.android.connector

import android.content.DialogInterface
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import org.briarproject.bramble.api.lifecycle.LifecycleManager.LifecycleState
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.matrix.MatrixAuthSession
import org.briarproject.briar.api.matrix.MatrixAuthState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.matrix.rustcomponents.sdk.ClientException
import org.matrix.rustcomponents.sdk.ErrorKind
import org.matrix.rustcomponents.sdk.EventOrTransactionId
import org.matrix.rustcomponents.sdk.FakeMatrixSdkState
import org.matrix.rustcomponents.sdk.FakeRoomSpec
import org.matrix.rustcomponents.sdk.FakeTimelineEventSpec
import org.matrix.rustcomponents.sdk.TimelineDiff
import org.matrix.rustcomponents.sdk.TimelineItem
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast
import java.util.logging.Handler
import java.util.logging.LogRecord
import java.util.logging.Logger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = LifecycleApplication::class)
class MatrixReportMessageTest {
	private val client = org.briarproject.briar.matrix.ReflectiveMatrixHomeserverDiscoveryClient()
	private val logged = StringBuilder()
	private val handler = object : Handler() {
		override fun publish(record: LogRecord) {
			logged.append(record.message).append(record.parameters?.joinToString())
			logged.append(record.thrown?.stackTraceToString())
		}

		override fun flush() = Unit
		override fun close() = Unit
	}

	@After
	fun tearDown() {
		Logger.getLogger("").removeHandler(handler)
		client.close()
		FakeMatrixSdkState.reset()
		ShadowToast.reset()
	}

	@Test
	fun reportsIncomingMessagesAndHandlesRotationRemovalFailureAndSessionLoss() {
		val sdk = FakeMatrixSdkState
		val room = "!room:ex"
		val ok = MatrixAuthSession.RecoverableErrorDetail.NONE
		val ready = MatrixAuthSession.Snapshot(MatrixAuthState.READY, ok, userId = "@self:home.ex")
		var snap = ready
		var expired = 0
		client.setOnSessionExpiredListener { expired++ }
		assertEquals(ok, client.login("https://matrix.example.org", "a", "p"))
		fun event(id: String, own: Boolean = false, redacted: Boolean = false) = FakeTimelineEventSpec(
			EventOrTransactionId.EventId(id),
			if (own) "@self:home.ex" else "@bob:ex",
			"body $id",
			1_000uL,
			own = own,
			redacted = redacted,
		)
		sdk.roomsToReturn = listOf(FakeRoomSpec(room))
		sdk.timelineDiffsToReturn = listOf(
			TimelineDiff.Reset(
				listOf(event("\$in"), event("\$own", own = true), event("\$gone", redacted = true))
					.map(::TimelineItem),
			),
		)
		val auth = mock(MatrixAuthSession::class.java)
		`when`(auth.getSnapshot()).thenAnswer { snap }
		val clock = mock(org.briarproject.bramble.api.system.Clock::class.java)
		val conn = org.briarproject.briar.matrix.MatrixRoomConnector(client, auth, client, client, clock)
		val app = RuntimeEnvironment.getApplication() as LifecycleApplication
		org.briarproject.briar.android.Localizer.initialize(app.getSharedPreferences("test", 0))
		with(app.component) {
			`when`(accountManager().hasDatabaseKey()).thenReturn(true)
			`when`(lifecycleManager().lifecycleState).thenReturn(LifecycleState.RUNNING)
			`when`(connectorRegistry().connectors).thenReturn(listOf(conn))
			`when`(matrixAuthSession()).thenReturn(auth)
			`when`(ioExecutor()).thenReturn { it.run() }
		}
		val src = org.briarproject.briar.api.connector.ConnectorSources.MATRIX_ID
		val intent = ConnectorConversationActivity.intent(app, src, room, "Project")
		val ctrl = Robolectric.buildActivity(ConnectorConversationActivity::class.java, intent)
		var act = ctrl.get().apply { setTheme(R.style.BriarTheme) }.also { ctrl.setup() }
		fun idle() = shadowOf(act.mainLooper).idle()
		fun menuHasReport(body: String): Boolean {
			idle()
			val recycler = act.findViewById<View>(R.id.connectorConversationList)
				.findViewById<RecyclerView>(R.id.recyclerView)
			recycler.measure(
				View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
				View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.EXACTLY),
			)
			recycler.layout(0, 0, 1000, 4000)
			val holder = (0 until recycler.childCount)
				.map { recycler.getChildViewHolder(recycler.getChildAt(it)) }
				.filterIsInstance<ConnectorConversationAdapter.MessageViewHolder>()
				.first {
					it.itemView.findViewById<TextView>(R.id.connectorMessageText).text.contains(body)
				}
			holder.latestPopupMenu = null
			holder.itemView.performLongClick()
			val menu = holder.latestPopupMenu?.menu ?: return false
			val item = menu.findItem(ConnectorConversationAdapter.MessageViewHolder.ACTION_REPORT)
				?: return false
			menu.performIdentifierAction(item.itemId, 0)
			idle()
			return true
		}
		fun dialog(): AlertDialog? = (
			act.supportFragmentManager
				.findFragmentByTag(ConnectorReportMessageDialogFragment.TAG)
				as? ConnectorReportMessageDialogFragment
			)?.dialog as? AlertDialog
		fun open(): EditText {
			assertTrue(menuHasReport("body \$in"))
			return dialog()!!.findViewById(android.R.id.edit)!!
		}
		fun send(): String? {
			ShadowToast.reset()
			dialog()!!.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
			idle()
			return ShadowToast.getTextOfLatestToast()
		}
		Logger.getLogger("").addHandler(handler)
		ShadowLog.clear()

		assertFalse(menuHasReport("body \$own"))
		assertFalse(menuHasReport(act.getString(R.string.connector_message_deleted)))
		open().setText("   ")
		val message = dialog()!!.findViewById<TextView>(android.R.id.message)!!.text.toString()
		assertTrue(message.contains("home.ex"))
		val sent = act.getString(R.string.matrix_report_sent)
		assertEquals(sent, send())
		assertEquals(Triple(room, "\$in", null), sdk.reportedContent.last())

		open().setText("x".repeat(2000))
		ctrl.recreate()
		act = ctrl.get()
		idle()
		val restored = dialog()!!.findViewById<EditText>(android.R.id.edit)!!.text.toString()
		assertEquals(ConnectorReportMessageDialogFragment.MAX_REASON_CHARS, restored.length)
		assertEquals(sent, send())
		assertEquals(restored, sdk.reportedContent.last().third)

		open().setText("secret reason")
		sdk.reportContentFailureToThrow = ClientException.Generic("secret reason \$in", "")
		assertEquals(act.getString(R.string.matrix_report_failed), send())
		assertEquals(0, expired)

		open()
		val lost = act.getString(R.string.matrix_report_session_lost)
		sdk.reportContentFailureToThrow =
			ClientException.MatrixApi(ErrorKind.Forbidden, "M_UNKNOWN_TOKEN", "expired", "")
		assertEquals(lost, send())
		assertEquals(1, expired)
		sdk.reportContentFailureToThrow = null
		val attempts = sdk.reportedContent.size

		open()
		snap = MatrixAuthSession.Snapshot(MatrixAuthState.READY, ok, userId = "@other:home.ex")
		assertEquals(lost, send())
		snap = ready

		val stale = conn.prepareReport(room)!!
		client.logout()
		val sessionLost = org.briarproject.briar.api.connector.ConnectorMessageReporter
			.ReportResult.SESSION_LOST
		assertEquals(sessionLost, stale.report("\$in", null))
		assertNull(client.prepareReport(room))
		assertEquals(ok, client.login("https://matrix.example.org", "a", "p"))

		// The row is redacted while its confirmation is open.
		act.confirmReportMessage(room, "\$gone", "@self:home.ex", "late")
		idle()
		assertEquals(
			act.getString(R.string.matrix_report_removed),
			ShadowToast.getTextOfLatestToast(),
		)
		assertEquals(attempts, sdk.reportedContent.size)

		val allLogs = logged.toString() +
			ShadowLog.getLogs().joinToString { "${it.msg} ${it.throwable?.stackTraceToString()}" }
		assertFalse(allLogs.contains("secret reason"))
		assertFalse(allLogs.contains("\$in"))
	}
}
