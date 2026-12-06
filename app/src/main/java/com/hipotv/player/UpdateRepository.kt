package com.hipotv.player

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal const val UPDATE_TAG = "HipoTV-Update"

/** A failure the updater can explain to the user. [detail] is for the developer log only. */
internal class UpdateException(val error: UpdateError, detail: String, cause: Throwable? = null) :
    Exception(detail, cause)

/** Network access shared by the release check and the APK download. HTTPS to GitHub only, redirects checked. */
internal object UpdateHttp {
    private const val CONNECT_MS = 15_000
    private const val READ_MS = 30_000
    private const val MAX_REDIRECTS = 5

    /**
     * Opens [url] and follows redirects by hand, because each hop must stay on HTTPS and on a GitHub host.
     * The caller reads the response code and must call disconnect().
     */
    fun open(url: String, headers: Map<String, String>): HttpURLConnection {
        var current = url
        repeat(MAX_REDIRECTS + 1) {
            if (!UpdateRules.isTrustedRedirect(current)) throw IOException("refusing to connect to an untrusted address")
            val conn = URL(current).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = CONNECT_MS
            conn.readTimeout = READ_MS
            conn.setRequestProperty("User-Agent", "HipoTV/${BuildConfig.VERSION_NAME}")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            val code = conn.responseCode
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException("redirect without a location")
                current = URL(URL(current), location).toString()
            } else {
                return conn
            }
        }
        throw IOException("too many redirects")
    }

    /** Reads at most [limit] bytes as UTF-8; anything bigger is not a document this app expects. */
    fun readText(conn: HttpURLConnection, limit: Int): String {
        conn.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (out.size() + n > limit) throw IOException("response larger than $limit bytes")
                out.write(buffer, 0, n)
            }
            return out.toString("UTF-8")
        }
    }

    /** Whether the failure means "no network" rather than "server trouble". */
    fun isOffline(e: IOException) =
        e is UnknownHostException || e is ConnectException || e is SocketTimeoutException || e is NoRouteToHostException
}

internal sealed interface Fetch {
    data class Found(val update: AvailableUpdate) : Fetch
    /** The repository has no published release yet. Not an error. */
    object NoRelease : Fetch
    data class Failed(val error: UpdateError, val detail: String) : Fetch
}

/**
 * Asks GitHub for the latest published stable release (drafts and prereleases are never returned by
 * `releases/latest`) and joins it with the manifest CI attached. The release JSON is cached with its ETag,
 * so a repeat check is a conditional request that GitHub answers with 304 and does not count as rate limited.
 */
internal class UpdateRepository(context: Context, private val repo: String, private val appId: String) {
    private val prefs = context.getSharedPreferences("hipotv_update_cache", Context.MODE_PRIVATE)

    /** When automatic checks must stay quiet because GitHub said "too many requests". */
    fun blockedUntilMs(): Long = prefs.getLong("blocked_until", 0L)

    suspend fun fetch(): Fetch = withContext(Dispatchers.IO) {
        try {
            fetchBlocking()
        } catch (e: UpdateException) {
            Log.w(UPDATE_TAG, "check failed: ${e.error} ${e.message}")
            Fetch.Failed(e.error, e.message.orEmpty())
        } catch (e: IOException) {
            Log.w(UPDATE_TAG, "check failed: ${e.javaClass.simpleName} ${e.message}")
            Fetch.Failed(if (UpdateHttp.isOffline(e)) UpdateError.OFFLINE else UpdateError.SERVER, e.toString())
        }
    }

    private fun fetchBlocking(): Fetch {
        val etag = prefs.getString("etag", null)
        val cached = prefs.getString("release", null)
        val headers = HashMap<String, String>()
        headers["Accept"] = "application/vnd.github+json"
        headers["X-GitHub-Api-Version"] = "2022-11-28"
        if (etag != null && cached != null) headers["If-None-Match"] = etag

        val conn = UpdateHttp.open("https://api.github.com/repos/$repo/releases/latest", headers)
        val json: String = try {
            when (val code = conn.responseCode) {
                200 -> {
                    val text = UpdateHttp.readText(conn, MAX_RELEASE_BYTES)
                    // Only a document that parses is worth keeping.
                    if (UpdateParser.release(text) != null) {
                        prefs.edit().putString("release", text).putString("etag", conn.getHeaderField("ETag")).apply()
                    }
                    text
                }
                304 -> cached ?: throw UpdateException(UpdateError.SERVER, "304 without a cached release")
                404 -> return Fetch.NoRelease
                403, 429 -> {
                    val limited = code == 429 || conn.getHeaderField("X-RateLimit-Remaining") == "0" ||
                        conn.getHeaderField("Retry-After") != null
                    if (!limited) throw UpdateException(UpdateError.SERVER, "http 403")
                    prefs.edit().putLong("blocked_until", rateLimitEnd(conn)).apply()
                    throw UpdateException(UpdateError.RATE_LIMITED, "http $code, blocked until ${blockedUntilMs()}")
                }
                else -> throw UpdateException(UpdateError.SERVER, "http $code")
            }
        } finally {
            conn.disconnect()
        }
        prefs.edit().remove("blocked_until").apply()

        val release = UpdateParser.release(json) ?: throw UpdateException(UpdateError.INVALID_METADATA, "release JSON did not parse")
        val manifestAsset = release.assets.firstOrNull { it.name == MANIFEST_ASSET }
            ?: throw UpdateException(UpdateError.NO_APK, "release ${release.tag} has no $MANIFEST_ASSET")
        if (!UpdateRules.isTrustedAssetUrl(manifestAsset.url, repo)) {
            throw UpdateException(UpdateError.INVALID_METADATA, "manifest url is not this repository's asset")
        }
        val manifest = readManifest(manifestAsset.url)
        return when (val r = UpdateRules.resolve(release, manifest, repo, appId, Build.VERSION.SDK_INT)) {
            is Resolution.Ok -> Fetch.Found(r.update)
            is Resolution.Rejected -> {
                Log.w(UPDATE_TAG, "release ${release.tag} rejected: ${r.detail}")
                Fetch.Failed(r.error, r.detail)
            }
        }
    }

    private fun readManifest(url: String): UpdateManifest {
        val conn = UpdateHttp.open(url, mapOf("Accept" to "application/octet-stream"))
        try {
            val code = conn.responseCode
            if (code != 200) throw UpdateException(UpdateError.SERVER, "manifest http $code")
            val text = UpdateHttp.readText(conn, MAX_MANIFEST_BYTES)
            return UpdateParser.manifest(text) ?: throw UpdateException(UpdateError.INVALID_METADATA, "manifest did not parse")
        } finally {
            conn.disconnect()
        }
    }

    private fun rateLimitEnd(conn: HttpURLConnection): Long {
        val now = System.currentTimeMillis()
        val retry = conn.getHeaderField("Retry-After")?.toLongOrNull()
        val reset = conn.getHeaderField("X-RateLimit-Reset")?.toLongOrNull()
        val end = when {
            retry != null -> now + retry * 1000
            reset != null -> reset * 1000
            else -> now + 60 * 60 * 1000
        }
        // Never believe a block longer than a day: a bad header must not disable updates for good.
        return end.coerceIn(now + 60_000, now + UpdateRules.DAY_MS)
    }

    private companion object {
        const val MAX_RELEASE_BYTES = 1024 * 1024
        const val MAX_MANIFEST_BYTES = 64 * 1024
    }
}
