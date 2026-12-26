package org.briarproject.briar.android.contact

import org.briarproject.bramble.test.TestUtils.getContact
import org.briarproject.briar.api.client.MessageTracker.GroupCount
import org.briarproject.briar.api.connector.ConnectorSources
import org.briarproject.briar.api.connector.ConnectorSource
import org.briarproject.briar.api.connector.ConnectorMediaKind
import org.briarproject.briar.api.connector.ConnectorMessageType
import org.briarproject.briar.api.identity.AuthorInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class InboxThreadAdapterTest {

	private val callback = InboxThreadAdapter.InboxThreadCallback()

	@Test
	fun testConnectorRowsUseGenericStableIds() {
		val item = connectorItem()

		assertEquals("messenger:123", item.stableId)
	}

	@Test
	fun testConnectorContentsCompareGenericFields() {
		val item = connectorItem(previewText = "synthetic preview")
		fun assertContentsChanged(changed: FakeConnectorInboxThreadItem) =
			assertEquals(false, callback.areContentsTheSame(item, changed))

		assertEquals(
			true to true,
			callback.areItemsTheSame(item, item.copy()) to
				callback.areContentsTheSame(item, item.copy()),
		)
		assertContentsChanged(item.copy(title = "new"))
		assertContentsChanged(item.copy(previewText = "new"))
		assertContentsChanged(item.copy(previewType = ConnectorMessageType.PHOTO))
		assertContentsChanged(item.copy(previewMediaKind = ConnectorMediaKind.AUDIO))
		assertContentsChanged(item.copy(previewMediaKind = ConnectorMediaKind.VIDEO))
		assertContentsChanged(item.copy(isLastMessageOutgoing = true))
		assertContentsChanged(item.copy(latestActivityMillis = 2L))
		assertContentsChanged(item.copy(unreadCount = 2))
		assertContentsChanged(item.copy(isMarkedUnread = true))
		assertContentsChanged(item.copy(isInvited = true))
		assertContentsChanged(item.copy(isMuted = true))
		assertContentsChanged(item.copy(isMuted = false))
	}

	@Test
	fun testConnectorContentsDetectIsInvitedChange() {
		val item = connectorItem()

		assertEquals(
			true,
			callback.areContentsTheSame(item, item.copy(isInvited = false)),
		)
		assertEquals(
			false,
			callback.areContentsTheSame(item, item.copy(isInvited = true)),
		)
	}

	@Test
	fun testMatrixRoomKindChangesRebindTheSameRow() {
		for (before in listOf(null, true, false)) {
			val item = connectorItem().copy(
				connectorSource = ConnectorSources.MATRIX,
				isDirect = before,
			)
			for (after in listOf(null, true, false)) {
				val refreshed = item.copy(isDirect = after)
				assertEquals(true, callback.areItemsTheSame(item, refreshed))
				assertEquals(before == after, callback.areContentsTheSame(item, refreshed))
			}
		}
	}

	@Test
	fun testConnectorContentsDetectUnreadCountChange() {
		val item = connectorItem().copy(unreadCount = 3)

		assertEquals(
			true,
			callback.areContentsTheSame(item, item.copy(unreadCount = 3)),
		)
		assertEquals(
			false,
			callback.areContentsTheSame(item, item.copy(unreadCount = 0)),
		)
		assertEquals(
			false,
			callback.areContentsTheSame(item, item.copy(unreadCount = null)),
		)
	}

	@Test
	fun testBriarContentsDetectAuthorInfoStatusChange() {
		val contact = getContact()
		val groupCount = GroupCount(0, 0, 1L)
		fun briarItem(status: AuthorInfo.Status) = BriarInboxThreadItem(
			ContactListItem(contact, AuthorInfo(status), false, groupCount),
		)

		assertEquals(
			true,
			callback.areContentsTheSame(
				briarItem(AuthorInfo.Status.VERIFIED),
				briarItem(AuthorInfo.Status.VERIFIED),
			),
		)
		assertEquals(
			false,
			callback.areContentsTheSame(
				briarItem(AuthorInfo.Status.VERIFIED),
				briarItem(AuthorInfo.Status.UNVERIFIED),
			),
		)
	}

	private fun connectorItem(previewText: String = "") = FakeConnectorInboxThreadItem(
		connectorSource = MESSENGER,
		connectorThreadId = "123",
		title = "synthetic title",
		latestActivityMillis = 1L,
		previewText = previewText,
	)

	private companion object {
		val MESSENGER = ConnectorSource("messenger", "Messenger")
	}
}
