package org.briarproject.briar.android.connector

import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal object ConnectorTimestampFormatter {
	fun format(timestamp: Long, locale: Locale, timeZone: TimeZone = TimeZone.getDefault()): String {
		val formatter = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM, locale)
		formatter.timeZone = timeZone
		return formatter.format(Date(timestamp))
	}
}
