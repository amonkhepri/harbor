package org.briarproject.briar.android.contact

import android.graphics.Color
import java.util.Locale

internal object ConnectorAvatarBadgeHelper {
	fun initials(title: String): String {
		val result = StringBuilder()
		var inWord = false
		var index = 0
		while (index < title.length && result.codePointCount(0, result.length) < 2) {
			val codePoint = title.codePointAt(index)
			if (Character.isLetterOrDigit(codePoint)) {
				if (!inWord) result.appendCodePoint(codePoint)
				inWord = true
			} else {
				inWord = false
			}
			index += Character.charCount(codePoint)
		}
		return if (result.isEmpty()) "?" else result.toString().uppercase(Locale.ROOT)
	}

	fun color(title: String): Int {
		val colors = intArrayOf(
			Color.rgb(48, 92, 130),
			Color.rgb(105, 69, 120),
			Color.rgb(36, 105, 94),
			Color.rgb(130, 73, 62),
			Color.rgb(107, 85, 40),
			Color.rgb(65, 78, 135),
		)
		return colors[(title.hashCode() and Int.MAX_VALUE) % colors.size]
	}
}
