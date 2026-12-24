package com.openlist.android

import com.openlist.android.core.model.FilePreviewCategory
import com.openlist.android.core.model.OpenListFileKind
import com.openlist.android.core.util.PathUtils
import com.openlist.android.core.util.SubtitleParser
import com.openlist.android.core.util.SubtitleTrack
import com.openlist.android.core.util.TextEncodingDetector
import com.openlist.android.data.network.OpenListApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.security.MessageDigest

class OpenListProtocolAndParsersTest {

    @Test
    fun testOpenListHashPasswordExactSha256Vector() {
        assertEquals("https://github.com/alist-org/alist", OpenListApi.STATIC_HASH_SALT)

        val expectedAdminHash = sha256Hex("admin-https://github.com/alist-org/alist")
        val actualAdminHash = OpenListApi.hashPassword("admin")

        assertEquals(64, actualAdminHash.length)
        assertTrue(Regex("^[0-9a-f]{64}$").matches(actualAdminHash))
        assertEquals(expectedAdminHash, actualAdminHash)

        // Case-sensitive password input and empty password salt vector
        assertFalse(actualAdminHash == OpenListApi.hashPassword("Admin"))
        assertEquals(
            sha256Hex("-https://github.com/alist-org/alist"),
            OpenListApi.hashPassword(""),
        )
        assertEquals(
            sha256Hex("密码123!-https://github.com/alist-org/alist"),
            OpenListApi.hashPassword("密码123!"),
        )
    }

    @Test
    fun testPathUtilsNormalizeServerBaseUrl() {
        // RFC 1918 172.16.0.0/12 boundary check
        assertEquals("http://172.16.0.1", PathUtils.normalizeServerBaseUrl("172.16.0.1"))
        assertEquals("http://172.31.255.1", PathUtils.normalizeServerBaseUrl("172.31.255.1"))
        assertEquals("https://172.15.0.1", PathUtils.normalizeServerBaseUrl("172.15.0.1"))
        assertEquals("https://172.32.0.1", PathUtils.normalizeServerBaseUrl("172.32.0.1"))

        // Localhost, loopback, RFC 1918 192.168/10, and .local hosts default to http://
        assertEquals("http://localhost:5244", PathUtils.normalizeServerBaseUrl("localhost:5244"))
        assertEquals("http://127.0.0.1:5244", PathUtils.normalizeServerBaseUrl("127.0.0.1:5244/"))
        assertEquals("http://192.168.1.50", PathUtils.normalizeServerBaseUrl("192.168.1.50/"))
        assertEquals("http://10.0.0.8", PathUtils.normalizeServerBaseUrl("10.0.0.8"))
        assertEquals("http://nas.local:5244", PathUtils.normalizeServerBaseUrl("nas.local:5244/"))

        // Public hosts (including custom ports) default to https://; explicit scheme normalized to lowercase; trailing slash trimmed
        assertEquals("https://files.example.com", PathUtils.normalizeServerBaseUrl("files.example.com/"))
        assertEquals("https://files.example.com:5244", PathUtils.normalizeServerBaseUrl("files.example.com:5244"))
        assertEquals("https://files.example.com/openlist", PathUtils.normalizeServerBaseUrl("files.example.com/openlist///"))
        assertEquals("http://Example.COM/openlist", PathUtils.normalizeServerBaseUrl("HTTP://Example.COM/openlist/"))

        // Invalid / blank URLs
        assertNull(PathUtils.normalizeServerBaseUrl(""))
        assertNull(PathUtils.normalizeServerBaseUrl("   "))
        assertNull(PathUtils.normalizeServerBaseUrl("ftp://files.example.com"))
    }

    @Test
    fun testPathUtilsResolveMediaUrlLoopbackAndSubpathPreservation() {
        val reverseProxyBase = "https://nas.example.com/openlist"

        // Rewrite 127.0.0.1 backend URL onto external server origin preserving /openlist subpath and query
        assertEquals(
            "https://nas.example.com/openlist/d/movies/clip.mp4?sign=abc:123",
            PathUtils.resolveMediaUrl(
                raw = "http://127.0.0.1:5244/d/movies/clip.mp4?sign=abc:123",
                serverBase = reverseProxyBase,
            ),
        )

        // Do not duplicate /openlist if already present in target path
        assertEquals(
            "https://nas.example.com/openlist/d/movies/clip.mp4",
            PathUtils.resolveMediaUrl(
                raw = "http://127.0.0.1:5244/openlist/d/movies/clip.mp4",
                serverBase = reverseProxyBase,
            ),
        )

        // Relative URL resolves against server origin and preserves /openlist subpath
        assertEquals(
            "https://nas.example.com/openlist/d/cover.jpg",
            PathUtils.resolveMediaUrl(
                raw = "/d/cover.jpg",
                serverBase = reverseProxyBase,
            ),
        )

        // Do NOT rewrite loopback target when serverBase itself is loopback
        assertEquals(
            "http://127.0.0.1:5244/d/movies/clip.mp4",
            PathUtils.resolveMediaUrl(
                raw = "http://127.0.0.1:5244/d/movies/clip.mp4",
                serverBase = "http://localhost:5244",
            ),
        )

        // Protocol-relative external CDN URL inherits server scheme
        assertEquals(
            "https://cdn.example.com/poster.webp",
            PathUtils.resolveMediaUrl(
                raw = "//cdn.example.com/poster.webp",
                serverBase = reverseProxyBase,
            ),
        )

        assertNull(PathUtils.resolveMediaUrl("   ", reverseProxyBase))
    }

    @Test
    fun testPathUtilsIsSameOriginDefaultPortsAndCrossOrigin() {
        // Explicit default ports equal implicit scheme defaults
        assertTrue(PathUtils.isSameOrigin("https://nas.example.com/a", "https://nas.example.com:443/b"))
        assertTrue(PathUtils.isSameOrigin("http://nas.example.com/a", "http://nas.example.com:80/b"))
        assertTrue(PathUtils.isSameOrigin("HTTPS://NAS.EXAMPLE.COM/x", "https://nas.example.com/y"))

        // Cross-origin mismatches must return false to prevent leaking auth tokens
        assertFalse(PathUtils.isSameOrigin("https://nas.example.com/a", "http://nas.example.com/a"))
        assertFalse(PathUtils.isSameOrigin("https://nas.example.com/a", "https://cdn.example.com/a"))
        assertFalse(PathUtils.isSameOrigin("http://nas.example.com:5244/a", "http://nas.example.com:5245/a"))
        assertFalse(PathUtils.isSameOrigin("not a url", "https://nas.example.com/a"))
    }

    @Test
    fun testPathUtilsDetectCategoryAll11CategoriesAndDotfiles() {
        // 1. FOLDER
        assertEquals(FilePreviewCategory.FOLDER, PathUtils.detectCategory("any.mp4", isDir = true))
        assertEquals(
            FilePreviewCategory.FOLDER,
            PathUtils.detectCategory("folder", isDir = false, typeHint = OpenListFileKind.FOLDER.raw),
        )
        // 2. VIDEO
        assertEquals(FilePreviewCategory.VIDEO, PathUtils.detectCategory("episode.MKV", isDir = false))
        assertEquals(
            FilePreviewCategory.VIDEO,
            PathUtils.detectCategory("stream_no_ext", isDir = false, typeHint = OpenListFileKind.VIDEO.raw),
        )
        // 3. IMAGE
        assertEquals(FilePreviewCategory.IMAGE, PathUtils.detectCategory("photo.heic", isDir = false))
        assertEquals(FilePreviewCategory.IMAGE, PathUtils.detectCategory("banner.webp", isDir = false))
        // 4. AUDIO
        assertEquals(FilePreviewCategory.AUDIO, PathUtils.detectCategory("track.flac", isDir = false))
        assertEquals(FilePreviewCategory.AUDIO, PathUtils.detectCategory("voice.opus", isDir = false))
        // 5. PDF
        assertEquals(FilePreviewCategory.PDF, PathUtils.detectCategory("spec.pdf", isDir = false))
        // 6. OFFICE
        assertEquals(FilePreviewCategory.OFFICE, PathUtils.detectCategory("report.docx", isDir = false))
        assertEquals(FilePreviewCategory.OFFICE, PathUtils.detectCategory("table.csv", isDir = false))
        // 7. WEB
        assertEquals(FilePreviewCategory.WEB, PathUtils.detectCategory("index.html", isDir = false))
        assertEquals(FilePreviewCategory.WEB, PathUtils.detectCategory("logo.svg", isDir = false))
        // 8. ARCHIVE
        assertEquals(FilePreviewCategory.ARCHIVE, PathUtils.detectCategory("backup.7z", isDir = false))
        assertEquals(FilePreviewCategory.ARCHIVE, PathUtils.detectCategory("vol1.cbz", isDir = false))
        // 9. CODE
        assertEquals(FilePreviewCategory.CODE, PathUtils.detectCategory("Main.kt", isDir = false))
        assertEquals(FilePreviewCategory.CODE, PathUtils.detectCategory("config.yaml", isDir = false))
        // 10. TEXT (extensions + exact filenames + dotfiles + .env.* prefix)
        assertEquals(FilePreviewCategory.TEXT, PathUtils.detectCategory("notes.md", isDir = false))
        assertEquals(FilePreviewCategory.TEXT, PathUtils.detectCategory("dialogue.srt", isDir = false))
        assertEquals(FilePreviewCategory.TEXT, PathUtils.detectCategory("README", isDir = false))
        assertEquals(FilePreviewCategory.TEXT, PathUtils.detectCategory("Makefile", isDir = false))
        assertEquals(FilePreviewCategory.TEXT, PathUtils.detectCategory("Dockerfile", isDir = false))
        assertEquals(FilePreviewCategory.TEXT, PathUtils.detectCategory(".gitignore", isDir = false))
        assertEquals(FilePreviewCategory.TEXT, PathUtils.detectCategory(".env", isDir = false))
        assertEquals(FilePreviewCategory.TEXT, PathUtils.detectCategory(".env.production", isDir = false))
        assertEquals(FilePreviewCategory.TEXT, PathUtils.detectCategory("/repo/.editorconfig", isDir = false))
        // 11. OTHER
        assertEquals(FilePreviewCategory.OTHER, PathUtils.detectCategory("firmware.bin", isDir = false))
        assertEquals(FilePreviewCategory.OTHER, PathUtils.detectCategory(".hidden_unknown", isDir = false))

        // Verify all 11 FilePreviewCategory enum entries are accounted for
        assertEquals(11, FilePreviewCategory.entries.size)

        // Path normalization & encoding sanity checks
        assertEquals("/a/c/d", PathUtils.normalizePath("/a/b/../c//./d/"))
        assertEquals("/a/b", PathUtils.parentPath("/a/b/c.txt"))
        assertEquals("/dir/%E4%B8%AD%E6%96%87%20file.mp4", PathUtils.encodePathSegments("/dir/中文 file.mp4"))
    }

    @Test
    fun testTextEncodingDetectorBomGb18030BinaryAndTruncatedUtf8() {
        // 1. UTF-8 BOM
        val utf8Text = "你好 OpenList UTF-8"
        val utf8BomBytes = ByteArrayOutputStream().apply {
            write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
            write(utf8Text.toByteArray(Charsets.UTF_8))
        }.toByteArray()
        val utf8BomRes = TextEncodingDetector.decode(utf8BomBytes)
        assertFalse(utf8BomRes.isBinary)
        assertEquals("UTF-8 BOM", utf8BomRes.encodingName)
        assertEquals(utf8Text, utf8BomRes.text)

        // 2. UTF-16 LE BOM
        val utf16Text = "Hello 世界 16"
        val utf16LeBytes = ByteArrayOutputStream().apply {
            write(byteArrayOf(0xFF.toByte(), 0xFE.toByte()))
            write(utf16Text.toByteArray(Charsets.UTF_16LE))
        }.toByteArray()
        val utf16LeRes = TextEncodingDetector.decode(utf16LeBytes)
        assertFalse(utf16LeRes.isBinary)
        assertEquals("UTF-16 LE", utf16LeRes.encodingName)
        assertEquals(utf16Text, utf16LeRes.text)

        // 3. UTF-16 BE BOM
        val utf16BeBytes = ByteArrayOutputStream().apply {
            write(byteArrayOf(0xFE.toByte(), 0xFF.toByte()))
            write(utf16Text.toByteArray(Charsets.UTF_16BE))
        }.toByteArray()
        val utf16BeRes = TextEncodingDetector.decode(utf16BeBytes)
        assertFalse(utf16BeRes.isBinary)
        assertEquals("UTF-16 BE", utf16BeRes.encodingName)
        assertEquals(utf16Text, utf16BeRes.text)

        // 4. GB18030 Chinese text
        val gbText = "中文GB18030编码字幕测试文本"
        val gbBytes = gbText.toByteArray(Charset.forName("GB18030"))
        val gbRes = TextEncodingDetector.decode(gbBytes)
        assertFalse(gbRes.isBinary)
        assertEquals("GB18030", gbRes.encodingName)
        assertEquals(gbText, gbRes.text)

        // 5. Binary NUL byte rejection
        val binaryBytes = byteArrayOf(0x41, 0x42, 0x00, 0x43, 0x44)
        assertTrue(TextEncodingDetector.looksBinary(binaryBytes))
        val binRes = TextEncodingDetector.decode(binaryBytes)
        assertTrue(binRes.isBinary)
        assertEquals("Binary", binRes.encodingName)
        assertEquals("", binRes.text)

        // 6. Truncated multi-byte UTF-8 tail safety: cut last byte of 3-byte CJK character "界"
        val fullUtf8 = "你好世界".toByteArray(Charsets.UTF_8)
        val truncatedUtf8 = fullUtf8.copyOf(fullUtf8.size - 1)
        val truncatedRes = TextEncodingDetector.decode(truncatedUtf8, isTruncated = true)
        assertFalse(truncatedRes.isBinary)
        assertEquals("UTF-8", truncatedRes.encodingName)
        assertEquals("你好世", truncatedRes.text)
    }

    @Test
    fun testSubtitleParserSrtVttMetadataMissingBlankLineAndTagStripping() {
        // 1. SRT with CRLF, HTML tags, HTML entities, ASS override tags, and missing blank-line separator
        val srt = listOf(
            "\uFEFF1",
            "00:00:01,500 --> 00:00:03,250",
            "{\\an8}<i>Hello</i> &amp; <b>World</b>",
            "2",
            "00:00:04,000 --> 00:00:06,500",
            "<font color=\"#ffcc00\">Second</font> &lt;cue&gt;&nbsp;ok",
        ).joinToString("\r\n")

        val srtTrack = SubtitleParser.parse(srt)
        assertFalse(srtTrack.isEmpty)
        assertEquals(2, srtTrack.cues.size)
        assertEquals(1.5, srtTrack.cues[0].startSeconds, 1e-6)
        assertEquals(3.25, srtTrack.cues[0].endSeconds, 1e-6)
        assertEquals("Hello & World", srtTrack.cues[0].text)
        assertEquals(4.0, srtTrack.cues[1].startSeconds, 1e-6)
        assertEquals(6.5, srtTrack.cues[1].endSeconds, 1e-6)
        assertEquals("Second <cue> ok", srtTrack.cues[1].text)

        // 2. WebVTT with WEBVTT header, NOTE, STYLE, REGION blocks, MM:SS.mmm timestamps, and cue settings
        val vtt = """
            WEBVTT - Example Track

            NOTE
            This is a multi-line note
            00:00:00.000 --> 00:00:00.500 should be ignored

            STYLE
            ::cue {
              color: yellow;
            }

            REGION
            id:top
            width:50%

            01:02.500 --> 01:05.000 align:start position:10%
            {\pos(10,20)}<c.highlight>First VTT line</c>
            Second VTT line
        """.trimIndent()

        val vttTrack = SubtitleParser.parse(vtt)
        assertEquals(1, vttTrack.cues.size)
        assertEquals(62.5, vttTrack.cues[0].startSeconds, 1e-6)
        assertEquals(65.0, vttTrack.cues[0].endSeconds, 1e-6)
        assertEquals("First VTT line\nSecond VTT line", vttTrack.cues[0].text)

        // Binary input returns SubtitleTrack.EMPTY
        assertEquals(SubtitleTrack.EMPTY, SubtitleParser.parse(byteArrayOf(0x00, 0x01, 0x02, 0x03)))
    }

    @Test
    fun testSubtitleParserOverlappingCuesActiveCueBinarySearch() {
        // Unsorted input with long background cue overlapping multiple shorter foreground cues
        val vtt = """
            WEBVTT

            00:00:12.000 --> 00:00:14.000
            Later cue

            00:00:01.000 --> 00:00:10.000
            Long background

            00:00:05.000 --> 00:00:07.000
            Second overlay

            00:00:02.000 --> 00:00:04.000
            Short foreground
        """.trimIndent()

        val track = SubtitleParser.parse(vtt)
        assertEquals(4, track.cues.size)

        // Before first cue
        assertNull(track.activeCue(0.5))
        // Only long background active
        assertEquals("Long background", track.activeCue(1.5))
        // Long background + short foreground overlapping
        assertEquals("Long background\nShort foreground", track.activeCue(3.0))
        // Gap after short foreground ends: prefixMaxEnd scanback must still find Long background
        assertEquals("Long background", track.activeCue(4.5))
        // Long background + second overlay overlapping
        assertEquals("Long background\nSecond overlay", track.activeCue(6.0))
        // Exact end boundary inclusive
        assertEquals("Long background", track.activeCue(10.0))
        // Gap between all cues
        assertNull(track.activeCue(11.0))
        // Later cue active
        assertEquals("Later cue", SubtitleParser.activeCue(track, 13.0))
        // After final cue & non-finite timestamps
        assertNull(track.activeCue(15.0))
        assertNull(track.activeCue(Double.NaN))
        assertNull(track.activeCue(Double.POSITIVE_INFINITY))
    }

    private fun sha256Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
