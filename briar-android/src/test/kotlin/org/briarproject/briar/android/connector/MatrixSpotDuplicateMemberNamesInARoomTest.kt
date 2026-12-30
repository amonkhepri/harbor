package org.briarproject.briar.android.connector

import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import android.widget.TextView
import org.briarproject.briar.R
import org.briarproject.briar.android.connector.ConnectorConversationActivity.MemberListView
import org.briarproject.briar.android.connector.ConnectorConversationActivityTest.LifecycleApplication
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Member
import org.briarproject.briar.api.connector.ConnectorRoomMembers.MemberPage
import org.briarproject.briar.api.connector.ConnectorRoomMembers.Membership
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [21], application = LifecycleApplication::class)
class MatrixSpotDuplicateMemberNamesInARoomTest {
	@Test
	fun flagsRepeatedNonblankNamesAndBoldsTheirIds() {
		val activity = Robolectric.buildActivity(ConnectorConversationActivity::class.java).get()
		activity.setTheme(R.style.BriarTheme)
		val content = MemberListView(activity)
		val page = MemberPage(
			listOf(
				Member("@a:ex", "Alex", Membership.JOINED),
				Member("@b:ex", "alex ", Membership.JOINED),
				Member("@c:ex", "Carol", Membership.JOINED),
				Member("@d:ex", " ", Membership.JOINED),
				Member("@e:ex", " ", Membership.JOINED),
			),
		)
		activity.bindMemberFilter(content, page)

		assertEquals("Alex (@a:ex) · Duplicate name", content.rowText("@a:ex"))
		assertEquals("alex (@b:ex) · Duplicate name", content.rowText("@b:ex"))
		assertEquals("@a:ex", content.boldText("@a:ex"))
		assertEquals("@b:ex", content.boldText("@b:ex"))
		assertEquals("Carol", content.rowText("@c:ex"))
		assertEquals("@d:ex", content.rowText("@d:ex"))

		// The other holder of the name is filtered out but still loaded.
		content.filter.setText("@b:")
		assertEquals("alex (@b:ex) · Duplicate name", content.rowText("@b:ex"))
		assertEquals("@b:ex", content.boldText("@b:ex"))

		content.filter.setText("carol")
		assertEquals("Carol (@c:ex)", content.rowText("@c:ex"))
		assertEquals("", content.boldText("@c:ex"))
	}

	private fun MemberListView.row(userId: String) = memberRows.findViewWithTag<TextView>(userId)

	private fun MemberListView.rowText(userId: String) = row(userId).text.toString()

	private fun MemberListView.boldText(userId: String): String {
		val text = row(userId).text as? Spanned ?: return ""
		return text.getSpans(0, text.length, StyleSpan::class.java)
			.filter { it.style == Typeface.BOLD }
			.joinToString { text.substring(text.getSpanStart(it), text.getSpanEnd(it)) }
	}
}
