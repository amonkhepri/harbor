package org.briarproject.briar.android.connector

import android.content.res.Resources
import org.briarproject.briar.R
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

	private class FakeResources : Resources(null, null, null) {
		override fun getString(id: Int): String = when (id) {
			R.string.connector_message_file -> "File"
			else -> error("unexpected $id")
		}

		override fun getString(id: Int, vararg args: Any?): String = when (id) {
			R.string.connector_file_accessibility_named -> "${args[0]}: ${args[1]}"
			R.string.connector_file_accessibility -> "${args[0]}, ${args[1]}"
			else -> error("unexpected $id")
		}
	}

	@Test
	fun fileAccessibilityUsesFormatStringsForNameAndStatus() {
		val r = FakeResources()
		assertEquals(
			"File: a.txt",
			ConnectorFileMetadataFormatter.formatFileAccessibility(r, "a.txt", null, null),
		)
		assertEquals(
			"File: a.txt, Downloaded",
			ConnectorFileMetadataFormatter.formatFileAccessibility(
				r, "a.txt", null, null, downloadStatus = "Downloaded",
			),
		)
	}
}
