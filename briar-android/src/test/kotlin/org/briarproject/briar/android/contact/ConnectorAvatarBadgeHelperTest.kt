package org.briarproject.briar.android.contact

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectorAvatarBadgeHelperTest {
	@Test
	fun initialsUseFirstLettersOfWordsAndHandleNonLetters() {
		assertEquals("R", ConnectorAvatarBadgeHelper.initials("room"))
		assertEquals("MR", ConnectorAvatarBadgeHelper.initials("matrix room"))
		assertEquals("MR", ConnectorAvatarBadgeHelper.initials("😀 matrix room"))
		assertEquals("?", ConnectorAvatarBadgeHelper.initials("😀"))
		assertEquals("HR", ConnectorAvatarBadgeHelper.initials("#hello, room!"))
		assertEquals("?", ConnectorAvatarBadgeHelper.initials("..."))
	}
}
