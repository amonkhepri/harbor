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

	@Test
	fun sanitizeFileNameRemovesUnicodeLineSeparators() {
		assertEquals("ab.txt", ConnectorFileMetadataFormatter.sanitizeFileName("a\u2028b\u2029.txt", "fb"))
		assertEquals("fb", ConnectorFileMetadataFormatter.sanitizeFileName("\u2028\u2029", "fb"))
		assertEquals("résumé日本.pdf", ConnectorFileMetadataFormatter.sanitizeFileName("résumé日本.pdf", "fb"))
		val bounded = ConnectorFileMetadataFormatter.sanitizeFileName("a\u2028".repeat(200) + ".txt", "fb")
		assertEquals(ConnectorFileMetadataFormatter.MAX_FILENAME_LENGTH, bounded.length)
		assertEquals(false, bounded.contains('\u2028'))
	}
}
