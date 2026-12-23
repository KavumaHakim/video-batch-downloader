package io.github.kavumahakim.vbd

/** The part of a video or song to save, in whole seconds. */
data class Clip(val start: Int, val end: Int) {
    val label: String get() = "${time(start)}–${time(end)}"

    /** For the file's name, where ":" is not allowed. */
    val fileLabel: String get() = "${time(start)}-${time(end)}".replace(':', '.')

    companion object {
        fun time(seconds: Int): String = Ytdlp.formatDuration(seconds.toDouble())

        /** "90", "1:30" or "1:02:03" in seconds; null when it is not a time. */
        fun seconds(text: String): Int? {
            val parts = text.trim().split(':')
            if (parts.size > 3 || parts.any { p -> p.isEmpty() || p.length > 5 || p.any { it !in '0'..'9' } }) return null
            if (parts.drop(1).any { it.toInt() > 59 }) return null
            return parts.fold(0) { total, p -> total * 60 + p.toInt() }
        }

        /** The clip between two typed times, or null when they do not make one. */
        fun of(start: String, end: String): Clip? {
            val from = seconds(start) ?: return null
            val to = seconds(end) ?: return null
            return if (to > from) Clip(from, to) else null
        }
    }
}
