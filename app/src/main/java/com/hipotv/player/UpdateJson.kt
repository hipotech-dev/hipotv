package com.hipotv.player

/**
 * A small strict JSON reader. The updater reads two tiny documents (a GitHub release and our own manifest),
 * and keeping the reader here, free of Android's org.json, lets unit tests run it on the JVM and avoids a
 * new dependency. Input that is not valid JSON throws [IllegalArgumentException]; callers treat that as
 * "invalid release metadata".
 */
internal object MiniJson {
    private const val MAX_DEPTH = 24

    fun parse(text: String): Any? {
        val reader = Reader(text)
        reader.skip()
        val value = reader.value(0)
        reader.skip()
        require(reader.atEnd()) { "unexpected text after JSON" }
        return value
    }

    @Suppress("UNCHECKED_CAST")
    fun obj(value: Any?): Map<String, Any?>? = value as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    fun arr(value: Any?): List<Any?>? = value as? List<Any?>

    private class Reader(private val s: String) {
        private var i = 0

        fun atEnd() = i >= s.length

        fun skip() {
            while (i < s.length && s[i].isWhitespace()) i++
        }

        fun value(depth: Int): Any? {
            require(depth <= MAX_DEPTH) { "JSON nested too deeply" }
            require(i < s.length) { "unexpected end of JSON" }
            return when (val c = s[i]) {
                '{' -> obj(depth)
                '[' -> list(depth)
                '"' -> string()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) number() else throw IllegalArgumentException("unexpected '$c' at $i")
            }
        }

        private fun literal(word: String, result: Any?): Any? {
            require(s.startsWith(word, i)) { "bad literal at $i" }
            i += word.length
            return result
        }

        private fun number(): Any {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            val token = s.substring(start, i)
            return token.toLongOrNull() ?: token.toDoubleOrNull() ?: throw IllegalArgumentException("bad number '$token'")
        }

        private fun string(): String {
            i++ // opening quote
            val out = StringBuilder()
            while (true) {
                require(i < s.length) { "unterminated string" }
                val c = s[i++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        require(i < s.length) { "unterminated escape" }
                        when (val e = s[i++]) {
                            '"', '\\', '/' -> out.append(e)
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                require(i + 4 <= s.length) { "short unicode escape" }
                                out.append(s.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> throw IllegalArgumentException("bad escape \\$e")
                        }
                    }
                    c < ' ' -> throw IllegalArgumentException("control character in string")
                    else -> out.append(c)
                }
            }
        }

        private fun list(depth: Int): List<Any?> {
            i++ // [
            val out = ArrayList<Any?>()
            skip()
            if (peek() == ']') { i++; return out }
            while (true) {
                skip()
                out += value(depth + 1)
                skip()
                when (next()) {
                    ',' -> continue
                    ']' -> return out
                    else -> throw IllegalArgumentException("expected , or ] at $i")
                }
            }
        }

        private fun obj(depth: Int): Map<String, Any?> {
            i++ // {
            val out = LinkedHashMap<String, Any?>()
            skip()
            if (peek() == '}') { i++; return out }
            while (true) {
                skip()
                require(peek() == '"') { "expected key at $i" }
                val key = string()
                skip()
                require(next() == ':') { "expected : at $i" }
                skip()
                out[key] = value(depth + 1)
                skip()
                when (next()) {
                    ',' -> continue
                    '}' -> return out
                    else -> throw IllegalArgumentException("expected , or } at $i")
                }
            }
        }

        private fun peek(): Char = if (i < s.length) s[i] else '\u0000'

        private fun next(): Char {
            require(i < s.length) { "unexpected end of JSON" }
            return s[i++]
        }
    }
}

/** Reads GitHub's release JSON and our manifest into the typed shapes the rules work on. */
internal object UpdateParser {
    /** Null when the text is not a release object. Only fields the updater uses are read. */
    fun release(json: String): ReleaseInfo? {
        try {
            val o = MiniJson.obj(MiniJson.parse(json)) ?: return null
            val assets = MiniJson.arr(o["assets"]).orEmpty().mapNotNull { a ->
                val m = MiniJson.obj(a) ?: return@mapNotNull null
                val name = m["name"] as? String ?: return@mapNotNull null
                val url = m["browser_download_url"] as? String ?: return@mapNotNull null
                ReleaseAsset(name, url, (m["size"] as? Long) ?: 0L, m["digest"] as? String)
            }
            return ReleaseInfo(
                tag = o["tag_name"] as? String ?: return null,
                title = o["name"] as? String ?: "",
                body = o["body"] as? String ?: "",
                publishedAt = o["published_at"] as? String,
                draft = o["draft"] == true,
                prerelease = o["prerelease"] == true,
                assets = assets,
            )
        } catch (e: IllegalArgumentException) {
            return null
        }
    }

    /** Null when the manifest is missing a field or has the wrong type for one. */
    fun manifest(json: String): UpdateManifest? {
        try {
            val o = MiniJson.obj(MiniJson.parse(json)) ?: return null
            val apk = MiniJson.obj(o["apk"]) ?: return null
            return UpdateManifest(
                packageName = o["packageName"] as? String ?: return null,
                versionCode = o["versionCode"] as? Long ?: return null,
                versionName = o["versionName"] as? String ?: return null,
                minSdk = (o["minSdk"] as? Long)?.toInt() ?: return null,
                apkName = apk["name"] as? String ?: return null,
                apkSize = apk["size"] as? Long ?: return null,
                sha256 = (apk["sha256"] as? String)?.lowercase() ?: return null,
            )
        } catch (e: IllegalArgumentException) {
            return null
        }
    }
}
