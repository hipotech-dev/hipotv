package com.hipotv.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateRulesTest {
    private val repo = "hipotech-dev/hipotv"
    private val appId = "com.hipotv.player"
    private val sha = "a".repeat(64)

    private fun asset(name: String = "HipoTV-v0.8.0.apk", url: String? = null, size: Long = 1000, digest: String? = null) =
        ReleaseAsset(name, url ?: "https://github.com/$repo/releases/download/v0.8.0/$name", size, digest)

    private fun release(vararg assets: ReleaseAsset, draft: Boolean = false, pre: Boolean = false) =
        ReleaseInfo("v0.8.0", "HipoTV 0.8.0", "notes", "2026-12-06T10:00:00Z", draft, pre, assets.toList())

    private fun manifest(
        pkg: String = appId, code: Long = 10, name: String = "0.8.0", minSdk: Int = 23,
        apk: String = "HipoTV-v0.8.0.apk", size: Long = 1000, sha256: String = sha,
    ) = UpdateManifest(pkg, code, name, minSdk, apk, size, sha256)

    private fun resolve(r: ReleaseInfo = release(asset()), m: UpdateManifest = manifest(), sdk: Int = 30) =
        UpdateRules.resolve(r, m, repo, appId, sdk)

    private fun rejected(r: Resolution) = (r as Resolution.Rejected).error

    // ---- version comparison ----

    @Test fun versionCodeDecidesNotNames() {
        assertEquals(UpdateVerdict.UPDATE_AVAILABLE, UpdateRules.verdict(9, 10))
        assertEquals(UpdateVerdict.UP_TO_DATE, UpdateRules.verdict(10, 10))
        assertEquals(UpdateVerdict.INSTALLED_IS_NEWER, UpdateRules.verdict(11, 10))
        // "0.10.0" > "0.9.0" by number even though it sorts lower as text; names are never compared.
        assertEquals(UpdateVerdict.UPDATE_AVAILABLE, UpdateRules.verdict(90, 100))
    }

    // ---- release metadata ----

    @Test fun goodReleaseIsOffered() {
        val ok = resolve() as Resolution.Ok
        assertEquals(10L, ok.update.versionCode)
        assertEquals("0.8.0", ok.update.versionName)
        assertEquals(sha, ok.update.sha256)
        assertEquals(1000L, ok.update.apkSize)
    }

    @Test fun draftAndPrereleaseAreIgnored() {
        assertEquals(UpdateError.INVALID_METADATA, rejected(resolve(release(asset(), draft = true))))
        assertEquals(UpdateError.INVALID_METADATA, rejected(resolve(release(asset(), pre = true))))
    }

    @Test fun missingApkAssetIsReported() {
        assertEquals(UpdateError.NO_APK, rejected(resolve(release(asset("other.apk")))))
        assertEquals(UpdateError.NO_APK, rejected(resolve(release())))
    }

    @Test fun manifestForAnotherAppIsRejected() {
        assertEquals(UpdateError.INVALID_METADATA, rejected(resolve(m = manifest(pkg = "com.evil.app"))))
    }

    @Test fun badManifestFieldsAreRejected() {
        assertEquals(UpdateError.INVALID_METADATA, rejected(resolve(m = manifest(code = 0))))
        assertEquals(UpdateError.INVALID_METADATA, rejected(resolve(m = manifest(name = " "))))
        assertEquals(UpdateError.INVALID_METADATA, rejected(resolve(m = manifest(sha256 = "xyz"))))
        assertEquals(UpdateError.INVALID_METADATA, rejected(resolve(m = manifest(size = 0))))
        assertEquals(UpdateError.INVALID_METADATA, rejected(resolve(m = manifest(apk = "../x.apk"))))
    }

    @Test fun downloadUrlMustBeThisRepositorysHttpsAsset() {
        val evil = "https://evil.example.com/$repo/releases/download/v0.8.0/HipoTV-v0.8.0.apk"
        val http = "http://github.com/$repo/releases/download/v0.8.0/HipoTV-v0.8.0.apk"
        val other = "https://github.com/someone/else/releases/download/v1/HipoTV-v0.8.0.apk"
        for (u in listOf(evil, http, other, "not a url")) {
            assertEquals(u, UpdateError.INVALID_METADATA, rejected(resolve(release(asset(url = u)))))
        }
    }

    @Test fun redirectsMustStayOnGitHubHttps() {
        assertTrue(UpdateRules.isTrustedRedirect("https://objects.githubusercontent.com/x?y=1"))
        assertTrue(UpdateRules.isTrustedRedirect("https://release-assets.githubusercontent.com/x"))
        assertTrue(UpdateRules.isTrustedRedirect("https://github.com/a/b"))
        assertFalse(UpdateRules.isTrustedRedirect("http://objects.githubusercontent.com/x"))
        assertFalse(UpdateRules.isTrustedRedirect("https://githubusercontent.com.evil.com/x"))
        assertFalse(UpdateRules.isTrustedRedirect("https://evilgithub.com/x"))
        assertFalse(UpdateRules.isTrustedRedirect("ftp://github.com/x"))
    }

    @Test fun githubDigestMustAgreeWithManifest() {
        assertTrue(resolve(release(asset(digest = "sha256:$sha"))) is Resolution.Ok)
        assertEquals(UpdateError.INVALID_METADATA, rejected(resolve(release(asset(digest = "sha256:" + "b".repeat(64))))))
    }

    @Test fun assetSizeMustAgreeWithManifest() {
        assertEquals(UpdateError.INVALID_METADATA, rejected(resolve(release(asset(size = 999)))))
        assertTrue(resolve(release(asset(size = 0))) is Resolution.Ok) // size unknown: manifest rules
    }

    @Test fun releaseNeedingNewerAndroidIsUnsupported() {
        assertEquals(UpdateError.UNSUPPORTED_ANDROID, rejected(resolve(m = manifest(minSdk = 31), sdk = 30)))
        assertTrue(resolve(m = manifest(minSdk = 30), sdk = 30) is Resolution.Ok)
    }

    // ---- the gate before the installer ----

    private val installed = PackageFacts(appId, 9, setOf("c1"))
    private val update = (resolve() as Resolution.Ok).update

    @Test fun matchingArchivePasses() {
        assertNull(UpdateRules.checkArchive(installed, PackageFacts(appId, 10, setOf("c1")), update))
    }

    @Test fun wrongPackageSignatureOrVersionIsRefused() {
        assertEquals(UpdateError.INVALID_APK, UpdateRules.checkArchive(installed, null, update))
        assertEquals(UpdateError.INVALID_APK, UpdateRules.checkArchive(installed, PackageFacts("com.x", 10, setOf("c1")), update))
        assertEquals(UpdateError.INVALID_APK, UpdateRules.checkArchive(installed, PackageFacts(appId, 11, setOf("c1")), update))
        assertEquals(UpdateError.SIGNATURE, UpdateRules.checkArchive(installed, PackageFacts(appId, 10, setOf("c2")), update))
        assertEquals(UpdateError.SIGNATURE, UpdateRules.checkArchive(installed, PackageFacts(appId, 10, emptySet()), update))
        assertEquals(UpdateError.SIGNATURE, UpdateRules.checkArchive(installed, PackageFacts(appId, 10, setOf("c1", "c2")), update))
    }

    @Test fun downgradeIsRefusedEvenWhenTheManifestSaysOtherwise() {
        val newer = PackageFacts(appId, 10, setOf("c1"))
        assertEquals(UpdateError.DOWNGRADE, UpdateRules.checkArchive(newer, PackageFacts(appId, 10, setOf("c1")), update))
    }

    // ---- checksums ----

    @Test fun sha256OfAFile() {
        val f = File.createTempFile("hipo", ".bin")
        try {
            f.writeText("abc")
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Hashing.sha256(f))
            assertEquals(Hashing.sha256(f), Hashing.sha256("abc".toByteArray()))
        } finally {
            f.delete()
        }
    }

    @Test fun checksumComparisonIgnoresCaseButNothingElse() {
        val good = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        assertTrue(UpdateRules.checksumMatches(good, good.uppercase()))
        assertFalse(UpdateRules.checksumMatches(good, good.dropLast(1) + "0"))
        assertFalse(UpdateRules.checksumMatches(good, ""))
    }

    // ---- when to check and when to prompt ----

    private val day = UpdateRules.DAY_MS

    @Test fun launchChecksAreThrottledAndManualOnesAreNot() {
        val now = 1_000_000_000L
        assertTrue(UpdateRules.shouldCheck(now, 0, UpdateRules.LAUNCH_CHECK_GAP_MS, 0))
        assertFalse(UpdateRules.shouldCheck(now, now - 1000, UpdateRules.LAUNCH_CHECK_GAP_MS, 0))
        assertTrue(UpdateRules.shouldCheck(now, now - UpdateRules.LAUNCH_CHECK_GAP_MS, UpdateRules.LAUNCH_CHECK_GAP_MS, 0))
        assertTrue(UpdateRules.shouldCheck(now, now - 1000, 0, 0)) // manual: gap 0
        assertTrue(UpdateRules.shouldCheck(now, now + 5 * day, UpdateRules.LAUNCH_CHECK_GAP_MS, 0)) // clock went back
    }

    @Test fun rateLimitBlocksChecksUntilItEnds() {
        val now = 1_000_000_000L
        assertFalse(UpdateRules.shouldCheck(now, 0, 0, now + 1000))
        assertTrue(UpdateRules.shouldCheck(now, 0, 0, now - 1))
    }

    @Test fun promptRules() {
        val now = 1_000_000_000L
        fun prompt(installed: Long = 9, latest: Long = 10, snoozedCode: Long = 0, until: Long = 0, playing: Boolean = false) =
            UpdateRules.shouldPrompt(now, installed, latest, snoozedCode, until, playing)
        assertTrue(prompt())
        assertFalse(prompt(installed = 10))
        assertFalse(prompt(installed = 11))
        assertFalse(prompt(playing = true))
        assertFalse(prompt(snoozedCode = 10, until = now + day))             // postponed
        assertTrue(prompt(snoozedCode = 10, until = now - 1))                 // postponement over
        assertTrue(prompt(snoozedCode = 9, until = now + day))                // a newer release asks again
        assertTrue(prompt(snoozedCode = 10, until = now + 30 * day))          // implausible clock: ignored
    }

    @Test fun remindIntervals() {
        assertEquals(1000 + day, UpdateRules.remindAtMs(1000, 0))
        assertEquals(1000 + 3 * day, UpdateRules.remindAtMs(1000, 1))
        assertEquals(1000 + 7 * day, UpdateRules.remindAtMs(1000, 2))
        assertEquals(1000 + 7 * day, UpdateRules.remindAtMs(1000, 99))
    }

    @Test fun freeSpaceNeedIncludesMarginAndCountsPartialFile() {
        val mb = 1024L * 1024
        assertEquals(100 * mb + 10 * mb + 16 * mb, UpdateRules.requiredFreeBytes(100 * mb, 0))
        assertEquals(40 * mb + 10 * mb + 16 * mb, UpdateRules.requiredFreeBytes(100 * mb, 60 * mb))
    }

    // ---- JSON ----

    private val releaseJson = """
        {"url":"x","tag_name":"v0.8.0","name":"HipoTV 0.8.0","draft":false,"prerelease":false,
         "published_at":"2026-12-06T10:00:00Z","body":"## Fixes\r\n- One é\n",
         "assets":[{"name":"HipoTV-v0.8.0.apk","size":1000,"digest":"sha256:$sha",
                    "browser_download_url":"https://github.com/$repo/releases/download/v0.8.0/HipoTV-v0.8.0.apk","id":1.5e3},
                   {"name":"broken"}]}
    """.trimIndent()

    private val manifestJson = """
        {"schema":1,"packageName":"$appId","versionCode":10,"versionName":"0.8.0","minSdk":23,
         "apk":{"name":"HipoTV-v0.8.0.apk","size":1000,"sha256":"${sha.uppercase()}"},"certSha256":"ab"}
    """.trimIndent()

    @Test fun parsesGitHubReleaseAndSkipsMalformedAssets() {
        val r = UpdateParser.release(releaseJson)!!
        assertEquals("v0.8.0", r.tag)
        assertEquals(1, r.assets.size)
        assertEquals("sha256:$sha", r.assets[0].digest)
        assertTrue(r.body.contains("é"))
        assertFalse(r.draft)
    }

    @Test fun parsedMetadataEndToEnd() {
        val r = UpdateParser.release(releaseJson)!!
        val m = UpdateParser.manifest(manifestJson)!!
        assertEquals(sha, m.sha256) // lower-cased
        assertTrue(UpdateRules.resolve(r, m, repo, appId, 34) is Resolution.Ok)
    }

    /** The exact text the release workflow's jq step produced in a dry run (pretty-printed, extra fields included). */
    @Test fun parsesTheManifestTheWorkflowWrites() {
        val ciText = """
{
  "schema": 1,
  "packageName": "com.hipotv.player",
  "versionCode": 10,
  "versionName": "0.8.0",
  "minSdk": 23,
  "apk": {
    "name": "HipoTV-v0.8.0.apk",
    "size": 7,
    "sha256": "1c5374c2d1e217b3f5e5140ed81c9dbc5a074ed23b8e9cf3b7c578419ed66d71"
  },
  "certSha256": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
}"""
        val m = UpdateParser.manifest(ciText)!!
        assertEquals(appId, m.packageName)
        assertEquals(10L, m.versionCode)
        assertEquals("0.8.0", m.versionName)
        assertEquals(23, m.minSdk)
        assertEquals("HipoTV-v0.8.0.apk", m.apkName)
        assertEquals(7L, m.apkSize)
        assertEquals("1c5374c2d1e217b3f5e5140ed81c9dbc5a074ed23b8e9cf3b7c578419ed66d71", m.sha256)
    }

    @Test fun invalidJsonIsHandledSafely() {
        for (bad in listOf("", "not json", "{", "[1,2", "{\"a\":}", "{\"a\":1} extra", "[]", "null", "\"s\"")) {
            assertNull(bad, UpdateParser.release(bad))
            assertNull(bad, UpdateParser.manifest(bad))
        }
        assertNull(UpdateParser.release("""{"name":"no tag"}"""))
        assertNull(UpdateParser.manifest("""{"packageName":"a","versionCode":"10","versionName":"x","minSdk":1,"apk":{}}"""))
        assertNull(UpdateParser.manifest("""{"packageName":"a","versionCode":10,"versionName":"x","minSdk":1}"""))
    }

    @Test fun deeplyNestedJsonIsRefusedNotCrashed() {
        val deep = "[".repeat(5000) + "]".repeat(5000)
        assertNull(UpdateParser.release(deep))
    }

    @Test fun miniJsonValues() {
        val o = MiniJson.obj(MiniJson.parse("""{"a":[1,-2,3.5,true,null,"x\n"],"b":{}}"""))!!
        assertEquals(listOf<Any?>(1L, -2L, 3.5, true, null, "x\n"), MiniJson.arr(o["a"]))
        assertNotNull(MiniJson.obj(o["b"]))
    }

    // ---- release notes ----

    @Test fun githubGeneratedNotesAreCleaned() {
        val body = """
            ## What's Changed
            * Fix crash when USB is removed by @someone in https://github.com/hipotech-dev/hipotv/pull/12
            * **Add** update [dialog](https://x.y/z) by @dev in https://github.com/hipotech-dev/hipotv/pull/13

            ## New Contributors
            * @someone made their first contribution in https://github.com/hipotech-dev/hipotv/pull/12

            **Full Changelog**: https://github.com/hipotech-dev/hipotv/compare/v0.7.2...v0.8.0
        """.trimIndent()
        val sections = ReleaseNotes.parse(body)
        assertEquals(1, sections.size)
        assertEquals("What's new", sections[0].title)
        assertEquals(listOf("Fix crash when USB is removed", "Add update dialog"), sections[0].items)
    }

    @Test fun handWrittenNotesAreGrouped() {
        val body = "### New features\n- Updater\n\n### Bug fixes\n- A\n- A\n\n### Performance\n- Faster scan\n### Improvements\n- Calmer sidebar"
        val titles = ReleaseNotes.parse(body).map { it.title }
        assertEquals(listOf("New features", "Bug fixes", "Performance", "Improvements"), titles)
        assertEquals(listOf("A"), ReleaseNotes.parse(body)[1].items) // duplicates dropped
    }

    @Test fun plainTextAndEmptyNotes() {
        assertEquals(listOf("Better playback."), ReleaseNotes.parse("Better playback.")[0].items)
        assertTrue(ReleaseNotes.parse("").isEmpty())
        assertTrue(ReleaseNotes.parse("**Full Changelog**: https://x").isEmpty())
    }

    @Test fun longNotesAreCapped() {
        val body = (1..40).joinToString("\n") { "- item $it " + "x".repeat(300) }
        val items = ReleaseNotes.parse(body)[0].items
        assertEquals(12, items.size)
        assertTrue(items.all { it.length <= 160 })
    }

    // ---- display helpers ----

    @Test fun formatting() {
        assertEquals("6 Dec 2026", UpdateFormat.date("2026-12-06T10:00:00Z"))
        assertNull(UpdateFormat.date("garbage"))
        assertNull(UpdateFormat.date(null))
        assertNull(UpdateFormat.date("2026-13-01"))
        assertEquals("45.5 MB", UpdateFormat.size((45.5 * 1024 * 1024).toLong()))
        assertEquals("", UpdateFormat.size(0))
        assertEquals(50, UpdateFormat.percent(50, 100))
        assertEquals(0, UpdateFormat.percent(5, 0))
        assertEquals(100, UpdateFormat.percent(500, 100))
    }
}
