package org.briarproject.briar.android.connector

import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectorTimestampFormatterTest {
	private val utc = TimeZone.getTimeZone("UTC")

	@Test
	fun formatsDateAndSecondsForDifferentLocalesAndEpochs() {
		assertEquals("Jan 1, 1970, 12:00:00 AM", ConnectorTimestampFormatter.format(0, Locale.US, utc))
		assertEquals(
			"14.11.2026, 14:02:15",
			ConnectorTimestampFormatter.format(1_794_664_935_000L, Locale.GERMANY, utc),
		)
	}
}
