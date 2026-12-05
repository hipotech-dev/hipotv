package com.hipotv.player

/** Result of verifying a candidate file. Stored in the database as [code]. */
enum class Validation(val code: Int) {
    /** Not checked yet: records created before verification existed. */
    UNVERIFIED(0),

    /** A genuine video the device can decode. */
    VALID(1),

    /** A genuine video whose codec this device cannot decode. Kept, with a compatibility warning. */
    UNSUPPORTED_CODEC(2),

    /** Not a video at all (source code, text, image, audio only...). */
    NOT_VIDEO(3),

    /** A recognisable video container that could not be read: corrupted, incomplete or drive gone. */
    UNREADABLE(4);

    /** Whether the video may appear in the library and play queues. */
    val usable: Boolean get() = this == VALID || this == UNSUPPORTED_CODEC || this == UNVERIFIED

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: UNVERIFIED
    }
}

/** What the media inspector found inside a file. Null from the inspector means it could not open it. */
data class ProbeData(
    val hasVideo: Boolean,
    val videoMime: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    val audioTracks: Int = 0,
    /** False only when the device is known to have no decoder for the video track. */
    val decoderAvailable: Boolean = true,
)

/** Final classification of a file, with the metadata worth caching. */
data class Verdict(
    val status: Validation,
    val mime: String = "",
    val container: String = "",
    val videoCodec: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Long = 0,
    val audioTracks: Int = 0,
)

enum class MimeVerdict { VIDEO, REJECTED, INCONCLUSIVE }

/** Outcome of the cheap checks, run before any media decoder is involved. */
sealed interface Precheck {
    data class Reject(val reason: String) : Precheck

    /** Worth opening with the media inspector. [container] is what the first bytes suggest, if anything. */
    data class Probe(val container: String?) : Precheck
}

/**
 * Decides whether a file is genuinely a video. Free of Android types so it can be unit tested.
 *
 * Signals, cheapest first: file name, MIME type, the first bytes of the file, and finally the media
 * inspector (see [AndroidMediaVerifier]). A name alone never makes a file a video, and a missing or
 * generic MIME type never rejects one.
 */
object MediaFileValidator {
    /** Bytes of the file start that [precheck] needs. */
    const val HEADER_BYTES = 2048

    val EXTENSIONS = setOf(
        "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v",
        "mpg", "mpeg", "ts", "mts", "m2ts", "3gp", "vob", "ogv",
    )

    fun extensionOf(name: String) = name.substringAfterLast('.', "").trim().lowercase()

    /**
     * Whether the name could belong to a video. Hidden files are refused: "._movie.mp4" is the
     * resource-fork stub macOS leaves on USB drives, not a video.
     */
    fun isCandidate(name: String): Boolean {
        if (name.startsWith('.')) return false
        return extensionOf(name) in EXTENSIONS
    }

    private val rejectedMimeExact = setOf(
        "application/json", "application/javascript", "application/x-javascript", "application/typescript",
        "application/x-typescript", "application/xml", "application/xhtml+xml", "application/pdf",
        "application/x-sh", "application/x-httpd-php", "application/x-yaml", "application/yaml",
        "application/toml", "application/sql", "application/msword", "application/rtf",
        "application/zip", "application/x-tar", "application/gzip",
    )

    fun classifyMime(mime: String?): MimeVerdict {
        val m = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        return when {
            m.isEmpty() || m == "application/octet-stream" || m == "binary/octet-stream" -> MimeVerdict.INCONCLUSIVE
            m.startsWith("video/") -> MimeVerdict.VIDEO
            m.startsWith("text/") || m.startsWith("image/") || m in rejectedMimeExact -> MimeVerdict.REJECTED
            m.startsWith("application/vnd.") -> MimeVerdict.REJECTED
            else -> MimeVerdict.INCONCLUSIVE
        }
    }

    /** The container the first bytes suggest, or null when no known signature is present. */
    fun sniff(h: ByteArray): String? {
        fun at(i: Int, text: String) =
            h.size >= i + text.length && text.indices.all { h[i + it] == text[it].code.toByte() }
        fun b(i: Int) = if (i in h.indices) h[i].toInt() and 0xFF else -1
        fun syncs(first: Int, step: Int) = (0..2).all { b(first + it * step) == 0x47 }

        return when {
            at(4, "ftyp") -> if (at(8, "qt  ")) "mov" else "mp4"
            at(4, "moov") || at(4, "mdat") || at(4, "wide") || at(4, "free") -> "mov"
            b(0) == 0x1A && b(1) == 0x45 && b(2) == 0xDF && b(3) == 0xA3 -> "matroska"
            at(0, "RIFF") && at(8, "AVI ") -> "avi"
            at(0, "FLV") && b(3) == 0x01 -> "flv"
            at(0, "OggS") -> "ogg"
            b(0) == 0x30 && b(1) == 0x26 && b(2) == 0xB2 && b(3) == 0x75 -> "asf"
            b(0) == 0 && b(1) == 0 && b(2) == 1 && (b(3) == 0xBA || b(3) == 0xB3) -> "mpegps"
            syncs(0, 188) -> "mpegts"
            syncs(4, 192) -> "m2ts"
            else -> null
        }
    }

    /** True when the bytes look like plain text: no NUL and no control characters other than whitespace. */
    fun looksLikeText(h: ByteArray): Boolean {
        if (h.isEmpty()) return false
        return h.all { v ->
            val c = v.toInt() and 0xFF
            c == 0x09 || c == 0x0A || c == 0x0D || (c >= 0x20 && c != 0x7F)
        }
    }

    /** Cheap checks on name, MIME type and the first bytes of the file. */
    fun precheck(name: String, mime: String?, header: ByteArray): Precheck {
        if (!isCandidate(name)) return Precheck.Reject("name")
        if (classifyMime(mime) == MimeVerdict.REJECTED) return Precheck.Reject("mime")
        if (header.isEmpty()) return Precheck.Reject("empty")
        val container = sniff(header)
        // A TypeScript module named config.mts has no container signature and reads as text.
        if (container == null && looksLikeText(header)) return Precheck.Reject("text")
        return Precheck.Probe(container)
    }

    /** Combines the cheap checks with what the media inspector found. */
    fun verdict(pre: Precheck.Probe, mime: String?, data: ProbeData?): Verdict {
        val shownMime = mime?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val container = pre.container.orEmpty()
        if (data == null) {
            // A known container that will not open is damaged. Anything else was never a video.
            val status = if (pre.container != null) Validation.UNREADABLE else Validation.NOT_VIDEO
            return Verdict(status, shownMime, container)
        }
        if (!data.hasVideo) return Verdict(Validation.NOT_VIDEO, shownMime, container, audioTracks = data.audioTracks)
        return Verdict(
            status = if (data.decoderAvailable) Validation.VALID else Validation.UNSUPPORTED_CODEC,
            mime = shownMime,
            container = container,
            videoCodec = data.videoMime,
            width = data.width,
            height = data.height,
            durationMs = data.durationMs,
            audioTracks = data.audioTracks,
        )
    }
}
