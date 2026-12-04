package org.briarproject.briar.android.connector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectorFileMetadataFormatterTest {
	@Test
	fun formatsDurationAndHandlesMissingOrInvalidValues() {
		assertEquals("0:42", ConnectorFileMetadataFormatter.formatDuration(42_999))
		assertEquals("60:00", ConnectorFileMetadataFormatter.formatDuration(3_600_000))
		assertEquals("0:00", ConnectorFileMetadataFormatter.formatDuration(0))
		assertNull(ConnectorFileMetadataFormatter.formatDuration(null))
		assertNull(ConnectorFileMetadataFormatter.formatDuration(-1))
	}
}
