package com.protube.app

import java.util.Locale

object Fmt {
    fun duration(s: Long): String {
        if (s < 0) return "LIVE"
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%d:%02d", m, sec)
    }

    fun views(v: Long): String = when {
        v < 0 -> ""
        v >= 1_000_000_000 -> String.format(Locale.US, "%.1fB views", v / 1e9)
        v >= 1_000_000 -> String.format(Locale.US, "%.1fM views", v / 1e6)
        v >= 1_000 -> String.format(Locale.US, "%.1fK views", v / 1e3)
        else -> "$v views"
    }
}
