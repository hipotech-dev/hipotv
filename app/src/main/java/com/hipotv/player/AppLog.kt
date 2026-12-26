package com.hipotv.player

/**
 * Removes private file locations from log text. A path, a content address or a library id is replaced by a short
 * code that is the same every time for the same input, so two lines about one file can still be matched up
 * without saying where the file is or what it is called. Free of Android types so it can be unit tested.
 */
object LogRedactor {
    /** Where a location ends: before the next key=value, a "@position" of a seek, or at the end of the line. */
    private const val END = """(?=\s+\w+=|@\d+(?:\s+->|\s*$)|\s*[\r\n]|\s*$)"""

    private val patterns = listOf(
        // content:// and file:// addresses.
        Regex("""(?:content|file)://\S+"""),
        // Library ids are "volume|path". The path may hold spaces, commas and brackets: run to the next
        // key=value or the end of the line, so no part of a name is left behind.
        Regex("""\b[\w.-]+\|.+?$END"""),
        // Document ids such as "1234-ABCD:Movies/x.mp4" or "primary:Movies/x.mp4".
        Regex("""\b(?:primary|[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}):.*?$END"""),
        // Plain file system paths.
        Regex("""/(?:storage|sdcard|mnt|data|emulated)/.*?$END"""),
    )

    /** An 8-digit code for [text]. Not reversible in practice for a path, and stable between lines of one run and the next. */
    fun code(text: String): String {
        var h = 0x811C9DC5.toInt()
        for (ch in text) { h = (h xor ch.code) * 0x01000193 }
        return "<" + Integer.toHexString(h).padStart(8, '0') + ">"
    }

    fun redact(text: String): String {
        var out = text
        for (p in patterns) out = p.replace(out) { code(it.value) }
        return out
    }
}

/**
 * Logging for everything outside the playback log. Release builds redact paths and print only the kind and
 * redacted message of an exception. Debug builds, or the "Debug logging" setting, print everything, for
 * troubleshooting on the user's own device.
 */
object AppLog {
    /** Set once by the application class. False means redacted output. */
    @Volatile var debugProvider: () -> Boolean = { false }

    val debug: Boolean get() = debugProvider()

    fun w(tag: String, message: String, error: Throwable? = null) = write(android.util.Log.WARN, tag, message, error)

    fun e(tag: String, message: String, error: Throwable? = null) = write(android.util.Log.ERROR, tag, message, error)

    internal fun format(message: String, error: Throwable?, debug: Boolean): String {
        if (debug) return message
        val reason = error?.let { " [${it.javaClass.simpleName}: ${LogRedactor.redact(it.message.orEmpty())}]" }.orEmpty()
        return LogRedactor.redact(message) + reason
    }

    private fun write(priority: Int, tag: String, message: String, error: Throwable?) {
        try {
            val d = debug
            val text = format(message, error, d)
            // The stack trace goes with it only when debugging: exception messages often hold paths.
            if (d && error != null) android.util.Log.println(priority, tag, text + "\n" + android.util.Log.getStackTraceString(error))
            else android.util.Log.println(priority, tag, text)
        } catch (_: Throwable) {
            // Plain JVM unit tests have no logcat.
        }
    }
}
