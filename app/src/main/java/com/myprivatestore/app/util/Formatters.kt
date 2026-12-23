package com.myprivatestore.app.util

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

object Formatters {

    /** Human-readable size using SI units, like Android's own file-size formatting. */
    fun bytes(bytes: Long): String {
        if (bytes < 1000) return "$bytes B"
        val units = listOf("kB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = -1
        while (value >= 1000 && unit < units.lastIndex) {
            value /= 1000
            unit++
        }
        val pattern = if (value >= 100) "%.0f %s" else "%.1f %s"
        return String.format(Locale.US, pattern, value, units[unit])
    }

    /** "Android 8.0 (API 26)" style label for an API level. */
    fun androidVersion(sdk: Int): String {
        val name = when (sdk) {
            21 -> "5.0"; 22 -> "5.1"; 23 -> "6.0"; 24 -> "7.0"; 25 -> "7.1"; 26 -> "8.0"; 27 -> "8.1"
            28 -> "9"; 29 -> "10"; 30 -> "11"; 31 -> "12"; 32 -> "12L"; 33 -> "13"; 34 -> "14"
            35 -> "15"; 36 -> "16"; 37 -> "17"
            else -> null
        }
        return if (name != null) "Android $name (API $sdk)" else "API $sdk"
    }

    fun dateTime(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
            .format(Instant.ofEpochMilli(millis).atZone(zone))

    /** Formats an ISO-8601 timestamp from store.json, or returns it unchanged if unparsable. */
    fun isoDate(iso: String): String = try {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(Instant.parse(iso).atZone(ZoneId.systemDefault()))
    } catch (_: Exception) {
        iso
    }
}
