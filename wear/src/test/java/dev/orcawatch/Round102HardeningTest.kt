package dev.orcawatch

import dev.orcawatch.critter.Look
import dev.orcawatch.critter.wcagContrast
import dev.orcawatch.orca.Bot
import dev.orcawatch.orca.BotDirectory
import dev.orcawatch.orca.BotState
import dev.orcawatch.orca.ClientKey
import dev.orcawatch.orca.Host
import dev.orcawatch.orca.ItemQuestion
import dev.orcawatch.orca.MarkdownImageLink
import dev.orcawatch.orca.OrcaClient
import dev.orcawatch.orca.PairingOffer
import dev.orcawatch.orca.TerminalListResult
import dev.orcawatch.orca.TerminalListRow
import dev.orcawatch.orca.extractMarkdownHttpsImages
import dev.orcawatch.orca.extractVisualImageSrcs
import dev.orcawatch.orca.stripMarkdownLinksLinear
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Round102HardeningTest {
    @Test
    fun redactUrlForDisplayStripsUserInfoQueryAndFragment() {
        val raw = "https://user:pass@api.example.com:8443/mcp/v1?token=secret#access_token=abc"
        val redacted = redactUrlForDisplay(raw)
        assertEquals("https://api.example.com:8443/mcp/v1", redacted)
        assertFalse(redacted.contains("user"))
        assertFalse(redacted.contains("pass"))
        assertFalse(redacted.contains("secret"))
        assertFalse(redacted.contains("token"))
        assertFalse(redacted.contains("access_token"))
    }

    @Test
    fun redactUrlForDisplayHandlesUnparseableInputWithoutLeakingSecrets() {
        val raw = "https://user:pass@bad host:8443/mcp/v1 path?token=topsecret#access_token=fragsecret"
        val redacted = redactUrlForDisplay(raw)
        assertFalse(redacted.contains("user"))
        assertFalse(redacted.contains("pass"))
        assertFalse(redacted.contains("topsecret"))
        assertFalse(redacted.contains("fragsecret"))
        assertFalse(redacted.contains("?"))
        assertFalse(redacted.contains("#"))
    }

    @Test
    fun redactUrlForDisplayLeavesCleanUrlsIntact() {
        val clean = "https://api.example.com:8443/mcp/v1"
        assertEquals(clean, redactUrlForDisplay(clean))
    }

    @Test
    fun redactArgsForDisplayRedactsSecretsAndPreservesBenignFlags() {
        val args = listOf(
            "serve",
            "--port",
            "8080",
            "--token",
            "super-secret-token",
            "--api-key=abc123",
            "-H",
            "Authorization: Bearer xyz-header-secret",
            "Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9",
        )
        val redacted = redactArgsForDisplay(args)
        assertTrue(redacted.contains("serve"))
        assertTrue(redacted.contains("--port"))
        assertTrue(redacted.contains("8080"))
        assertFalse(redacted.contains("super-secret-token"))
        assertFalse(redacted.contains("abc123"))
        assertFalse(redacted.contains("xyz-header-secret"))
        assertFalse(redacted.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"))
    }

    @Test
    fun redactArgsForDisplayRedactsUrlArgsAndExtendedSensitiveFlags() {
        val urlArgs = listOf(
            "connect",
            "https://host/sse?token=secret",
            "--endpoint=https://u:p@host/api?key=1",
            "wss://u:p@host/ws?auth=1",
        )
        val redactedUrls = redactArgsForDisplay(urlArgs)
        assertTrue(redactedUrls.contains("connect"))
        assertTrue(redactedUrls.contains("https://host/sse"))
        assertTrue(redactedUrls.contains("--endpoint=https://host/api"))
        assertTrue(redactedUrls.contains("wss://host/ws"))
        assertFalse(redactedUrls.contains("token=secret"))
        assertFalse(redactedUrls.contains("secret"))
        assertFalse(redactedUrls.contains("u:p@"))
        assertFalse(redactedUrls.contains("key=1"))
        assertFalse(redactedUrls.contains("auth=1"))
        assertFalse(redactedUrls.contains("?"))

        val flagArgs = listOf(
            "--access-token",
            "acc-val-1",
            "--client-secret=cli-val-2",
            "--auth-token",
            "auth-val-3",
            "--refresh-token=ref-val-4",
            "--private-key",
            "priv-val-5",
            "--bearer=bear-val-6",
        )
        val redactedFlags = redactArgsForDisplay(flagArgs)
        for (flag in listOf("--access-token", "--client-secret", "--auth-token", "--refresh-token", "--private-key", "--bearer")) {
            assertTrue("Expected flag $flag to remain visible in: $redactedFlags", redactedFlags.contains(flag))
        }
        for (secret in listOf("acc-val-1", "cli-val-2", "auth-val-3", "ref-val-4", "priv-val-5", "bear-val-6")) {
            assertFalse("Expected secret $secret to be redacted in: $redactedFlags", redactedFlags.contains(secret))
        }
    }

    @Test
    fun isAllowedVisualImageMimeAcceptsRasterTypesAndRejectsUnsafeOrUnsupportedTypes() {
        val allowed = listOf(
            "image/png",
            "image/jpeg",
            "image/jpg",
            "image/webp",
            "image/gif",
            "image/bmp",
            "image/png; charset=utf-8",
            null,
            "",
        )
        for (mime in allowed) {
            assertTrue("Expected allowed MIME: $mime", isAllowedVisualImageMime(mime))
        }

        val rejected = listOf(
            "image/svg+xml",
            "image/tiff",
            "text/html",
        )
        for (mime in rejected) {
            assertFalse("Expected rejected MIME: $mime", isAllowedVisualImageMime(mime))
        }
    }

    @Test
    fun shouldRetryHomeOrScanRejectsPermanentErrorsAndRetriesTransientOnes() {
        assertFalse(shouldRetryHomeOrScan("Orca no longer accepts this watch. Pair it again."))
        assertFalse(shouldRetryHomeOrScan("You have been SIGNED OUT on the host."))
        assertFalse(shouldRetryHomeOrScan("Please update Orca to continue."))
        assertFalse(shouldRetryHomeOrScan("The watch's away access has ended. Open the app at home to renew it."))

        assertTrue(shouldRetryHomeOrScan("Connection reset by peer"))
        assertTrue(shouldRetryHomeOrScan("Software caused connection abort"))
        assertTrue(shouldRetryHomeOrScan("Read timed out"))
        assertTrue(shouldRetryHomeOrScan(""))
    }

    @Test
    fun searchBackoffMsGrowsExponentiallyAndCapsAtFortyMinutes() {
        val fiveMin = 5 * 60_000L
        assertEquals(fiveMin, searchBackoffMs(-1))
        assertEquals(fiveMin, searchBackoffMs(0))
        assertEquals(10 * 60_000L, searchBackoffMs(1))
        assertEquals(20 * 60_000L, searchBackoffMs(2))
        assertEquals(40 * 60_000L, searchBackoffMs(3))
        assertEquals(40 * 60_000L, searchBackoffMs(4))
        assertEquals(40 * 60_000L, searchBackoffMs(100))
    }

    @Test
    fun redactArgsForDisplayHandlesSplitBearerQuotedCompoundUrlsAndHeaderFlags() {
        val splitBearer = redactArgsForDisplay(listOf("Authorization:", "Bearer", "split-secret"))
        assertTrue(splitBearer.contains("Authorization:"))
        assertTrue(splitBearer.contains("Bearer"))
        assertTrue(splitBearer.contains("•••"))
        assertFalse(splitBearer.contains("split-secret"))

        val splitHeaderBearer = redactArgsForDisplay(listOf("Header:", "Authorization: Bearer", "split-hdr-secret"))
        assertTrue(splitHeaderBearer.contains("Authorization: Bearer"))
        assertFalse(splitHeaderBearer.contains("split-hdr-secret"))

        val quotedAndCompound = redactArgsForDisplay(
            listOf(
                "--url=\"https://u:p@host/p?token=qsecret\"",
                "--env=API_URL=https://u:p@host?key=csecret",
            ),
        )
        assertTrue("Expected quoted URL preserved without secrets: $quotedAndCompound", quotedAndCompound.contains("--url=\"https://host/p\""))
        assertTrue("Expected compound URL preserved without secrets: $quotedAndCompound", quotedAndCompound.contains("--env=API_URL=https://host"))
        for (secret in listOf("u:p@", "qsecret", "csecret", "token=", "key=", "?")) {
            assertFalse("Unexpected secret fragment '$secret' in: $quotedAndCompound", quotedAndCompound.contains(secret))
        }

        val flags = listOf(
            "--x-api-key", "xak-1",
            "--cookie", "sid=ck-2",
            "--set-cookie=sid=sc-3",
            "--basic-auth", "ba-4",
            "--auth-header=ah-5",
            "--access_token", "at-6",
            "--client_secret=cs-7",
        )
        val redactedFlags = redactArgsForDisplay(flags)
        for (flag in listOf("--x-api-key", "--cookie", "--set-cookie", "--basic-auth", "--auth-header", "--access_token", "--client_secret")) {
            assertTrue("Expected flag $flag to remain visible in: $redactedFlags", redactedFlags.contains(flag))
        }
        for (secret in listOf("xak-1", "ck-2", "sc-3", "ba-4", "ah-5", "at-6", "cs-7")) {
            assertFalse("Expected secret $secret to be redacted in: $redactedFlags", redactedFlags.contains(secret))
        }
    }

    @Test
    fun formatGlanceAgeHandlesInvalidFreshMinutesHoursAndDays() {
        val now = 10L * 24L * 60L * 60_000L
        assertNull(formatGlanceAge(0L, now))
        assertNull(formatGlanceAge(-5_000L, now))
        assertNull(formatGlanceAge(now - 29L * 60_000L, now))
        assertNull(formatGlanceAge(now - (GLANCE_STALE_MS - 1L), now))
        assertEquals("30m ago", formatGlanceAge(now - GLANCE_STALE_MS, now))
        assertEquals("45m ago", formatGlanceAge(now - 45L * 60_000L, now))
        assertEquals("2h ago", formatGlanceAge(now - 2L * 60L * 60_000L, now))
        assertEquals("3d ago", formatGlanceAge(now - 3L * 24L * 60L * 60_000L, now))
    }

    @Test
    fun wcagContrastAndLookAccentsMeetMinimumContrastOnJvm() {
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        val dark = 0xFF0E0F16.toInt()
        val card = 0xFF202129.toInt()
        assertEquals(21.0, wcagContrast(black, white), 0.01)
        assertEquals(1.0, wcagContrast(dark, dark), 0.0001)

        val host = Host(null, "")
        val bots = listOf(
            Bot(host, "explicit-blue", "Blue", paused = false, asksBeforeActing = false, colour = "#0000FF"),
            Bot(host, "explicit-indigo", "Indigo", paused = false, asksBeforeActing = false, colour = "#1A237E"),
            Bot(host, "explicit-violet", "Violet", paused = false, asksBeforeActing = false, colour = "#311B92"),
        ) + (0 until 7).map { i ->
            Bot(host, "default-fur-$i", "Bot $i", paused = false, asksBeforeActing = false)
        }
        val looks = Look.of(bots)
        assertEquals(bots.size, looks.size)
        for ((key, look) in looks) {
            assertTrue("accent contrast on CARD for $key", wcagContrast(look.accent, card) >= 4.5)
            assertTrue("accent contrast on DARK for $key", wcagContrast(look.accent, dark) >= 4.5)
        }
    }

    @Test
    fun redactArgsForDisplayHandlesInlineCompoundSplitAndTabBearerTokens() {
        val inline = redactArgsForDisplay(listOf("--opt=Authorization: Bearer sk-123"))
        assertEquals("--opt=Authorization: Bearer •••", inline)
        assertFalse(inline.contains("sk-123"))

        val compound = redactArgsForDisplay(listOf("--env=AUTH=Bearer sk-456"))
        assertEquals("--env=AUTH=Bearer •••", compound)
        assertFalse(compound.contains("sk-456"))

        val split = redactArgsForDisplay(listOf("--opt=Authorization: Bearer", "sk-789"))
        assertEquals("--opt=Authorization: Bearer •••", split)
        assertFalse(split.contains("sk-789"))

        val tabbed = redactArgsForDisplay(listOf("--opt=Bearer\tsk-tab"))
        assertEquals("--opt=Bearer •••", tabbed)
        assertFalse(tabbed.contains("sk-tab"))
    }

    @Test
    fun heroButtonFitsRoundScreenAcrossWatchSizes() {
        for (s in listOf(384, 396, 450, 454)) {
            val smallSize = (s * 0.135f).toInt()
            val bigSize = (s * 0.165f).toInt()
            val gap = bigSize / 9 + smallSize / 9
            val bottomMargin = heroButtonBottomMargin(s, smallSize, bigSize, gap)
            val offsetX = (bigSize + smallSize) / 2f + gap
            assertTrue("right small button at ${s}px", heroButtonFitsRoundScreen(s, smallSize, offsetX, bottomMargin))
            assertTrue("left small button at ${s}px", heroButtonFitsRoundScreen(s, smallSize, -offsetX, bottomMargin))
            assertTrue("center big button at ${s}px", heroButtonFitsRoundScreen(s, bigSize, 0f, bottomMargin))
        }
    }

    @Test
    fun heroTextFitsAboveButtonsAcrossWatchSizesDensitiesAndFontScales() {
        for (s in listOf(384, 396, 450, 454)) {
            val maxLines = if (s <= 396) 1 else 2
            for (density in listOf(2.0f, 2.125f)) {
                for (fontScale in listOf(1.0f, 1.15f)) {
                    for (statusLines in 0..maxLines) {
                        assertTrue(
                            "Expected hero text to fit at s=$s density=$density fontScale=$fontScale statusLines=$statusLines",
                            heroTextFitsAboveButtons(s, density, fontScale, statusLines),
                        )
                    }
                }
            }
        }
        assertFalse(heroTextFitsAboveButtons(384, 2.125f, 1.15f, 2))
        assertFalse(heroTextFitsAboveButtons(396, 2.125f, 1.15f, 2))
    }

    @Test
    fun redactArgsForDisplayHandlesColonBearerEnvKeysBasicAuthAndPostgresUrls() {
        val colonBearer = redactArgsForDisplay(listOf("Authorization:Bearer", "tok-123"))
        assertEquals("Authorization:Bearer •••", colonBearer)
        assertFalse(colonBearer.contains("tok-123"))

        val envKey = redactArgsForDisplay(listOf("OPENAI_API_KEY=sk-secret-999"))
        assertEquals("OPENAI_API_KEY=•••", envKey)
        assertFalse(envKey.contains("sk-secret-999"))

        val nestedEnv = redactArgsForDisplay(listOf("--flag=DB_PASSWORD=pw-secret"))
        assertEquals("--flag=DB_PASSWORD=•••", nestedEnv)
        assertFalse(nestedEnv.contains("pw-secret"))

        val basicAuth = redactArgsForDisplay(listOf("-u", "admin:pass123"))
        assertEquals("-u •••", basicAuth)
        assertFalse(basicAuth.contains("admin:pass123"))
        assertFalse(basicAuth.contains("pass123"))

        val postgres = redactArgsForDisplay(listOf("postgres://u:p@db.internal/app?sslmode=require"))
        assertEquals("postgres://db.internal/app", postgres)
        assertFalse(postgres.contains("u:p@"))
        assertFalse(postgres.contains("sslmode"))
        assertFalse(postgres.contains("?"))
    }

    @Test
    fun extractVisualImageSrcsHandlesAdversarialUnclosedTagsQuickly() {
        assertEquals(
            listOf("chart.png"),
            extractVisualImageSrcs("""<img src="chart.png"><script><img src="bad.png"></script><img src="https://x/y.png">"""),
        )
        val srcs = timedUnder(50L, "extractVisualImageSrcs") {
            extractVisualImageSrcs("<img ".repeat(10_000))
        }
        assertEquals(emptyList<String>(), srcs)
    }

    @Test
    fun plainHandlesAdversarialInputsQuicklyAndStripsMarkdown() {
        assertEquals("Title\nSee docs", "## Title\nSee [docs](https://x)".plain())

        val brackets = "[".repeat(50_000)
        assertEquals(brackets, timedUnder(50L, "plain(open brackets)") { brackets.plain() })

        val unclosedLinks = "[a](".repeat(12_000)
        assertEquals(unclosedLinks, timedUnder(50L, "plain(unclosed links)") { unclosedLinks.plain() })

        val newlines = "\n".repeat(20_000)
        assertEquals("", timedUnder(50L, "plain(newlines)") { newlines.plain() })
    }

    @Test
    fun stripHtmlScriptAndStyleHandlesUnclosedAndAdversarialScriptTagsQuickly() {
        assertEquals("hi there !", stripHtmlScriptAndStyle("hi<script>alert(1)</script>there<style>.a{}</style>!"))

        val unclosed = stripHtmlScriptAndStyle("ok<script>alert(1)")
        assertEquals("ok", unclosed.trim())
        assertFalse(unclosed.contains("alert"))

        val adversarial = timedUnder(50L, "stripHtmlScriptAndStyle") {
            stripHtmlScriptAndStyle("<script>".repeat(6_000))
        }
        assertEquals("", adversarial.trim())
        assertFalse(adversarial.contains("script"))
    }

    @Test
    fun stripMarkdownLinksLinearAndQuestionLineHandleAdversarialBracketsQuickly() {
        assertEquals("See docs and pic", stripMarkdownLinksLinear("See [docs](https://x) and ![pic](a.png)"))
        assertEquals("Choose one for deploy", ItemQuestion.questionLine("## Choose [one](https://x) for **deploy**"))

        val brackets50k = "[".repeat(50_000)
        assertEquals(
            brackets50k,
            timedUnder(50L, "stripMarkdownLinksLinear") { stripMarkdownLinksLinear(brackets50k) },
        )

        val brackets10k = "[".repeat(10_000)
        assertEquals(
            brackets10k,
            timedUnder(50L, "ItemQuestion.questionLine") { ItemQuestion.questionLine(brackets10k) },
        )
    }

    @Test
    fun extractMarkdownHttpsImagesHandlesAdversarialInputsQuickly() {
        assertEquals(
            emptyList<MarkdownImageLink>(),
            timedUnder(50L, "extractMarkdownHttpsImages(open image)") {
                extractMarkdownHttpsImages("![".repeat(20_000))
            },
        )
        assertEquals(
            emptyList<MarkdownImageLink>(),
            timedUnder(50L, "extractMarkdownHttpsImages(unclosed angle)") {
                extractMarkdownHttpsImages("![a](<".repeat(20_000))
            },
        )
        val afterUnclosed = "![broken](<https://example.com/unclosed ![alt](https://example.com/a.png)"
        assertEquals(
            listOf(MarkdownImageLink("alt", "https://example.com/a.png")),
            extractMarkdownHttpsImages(afterUnclosed),
        )
    }

    @Test
    fun redactArgsForDisplayHandlesQuotedCompoundCustomTokenAuthAndSplitBearer() {
        assertEquals("--opt=\"TOKEN=•••\"", redactArgsForDisplay(listOf("--opt=\"TOKEN=secret\"")))
        assertEquals("--env=FOO=1;TOKEN=•••", redactArgsForDisplay(listOf("--env=FOO=1;TOKEN=secret")))
        assertEquals("--my-token=•••", redactArgsForDisplay(listOf("--my-token=secret")))
        assertEquals("--env=AUTH=•••", redactArgsForDisplay(listOf("--env=AUTH=basic_secret")))
        assertEquals("--env=TOKEN=Bearer •••", redactArgsForDisplay(listOf("--env=TOKEN=Bearer", "sk-123")))
    }

    @Test
    fun extractMarkdownHttpsImagesHandlesRound108AdversarialInputsLinearly() {
        // Warm up JIT once before timing to reduce flakiness under parallel load.
        extractMarkdownHttpsImages("![w](https://example.com/w.png)")

        val emptyCases = listOf(
            "unclosed angle >" to ("![a](<".repeat(20_000) + ">"),
            "unclosed angle >)" to ("![a](<".repeat(20_000) + ">)"),
            "open image ]" to ("![".repeat(20_000) + "]"),
            "open paren ((" to ("![a](".repeat(20_000) + "(".repeat(20_000)),
            "open paren (()" to ("![a](".repeat(20_000) + "(".repeat(20_000) + ")"),
            "unclosed title quote" to ("![a](<https://e.com/1> \"".repeat(10_000) + "\""),
            "trailing spaces angle malformed" to ("![a](<https://a".repeat(20_000) + " ".repeat(20_000) + ">)"),
        )
        for ((label, input) in emptyCases) {
            val actual = timedUnder(200L, "extractMarkdownHttpsImages($label)") {
                extractMarkdownHttpsImages(input)
            }
            assertEquals("Expected empty for $label", emptyList<MarkdownImageLink>(), actual)
        }

        val validTrailingSpaces = "![a](<https://example.com/a.png" + " ".repeat(20_000) + ">)"
        val recovered = timedUnder(200L, "extractMarkdownHttpsImages(trailing spaces angle valid)") {
            extractMarkdownHttpsImages(validTrailingSpaces)
        }
        assertEquals(listOf(MarkdownImageLink("a", "https://example.com/a.png")), recovered)
    }

    @Test
    fun extractMarkdownHttpsImagesHandlesRecoveryNestedAndTitleSyntax() {
        assertEquals(
            listOf(MarkdownImageLink("b", "https://example.com/b.png")),
            extractMarkdownHttpsImages("![a]![b](https://example.com/b.png)"),
        )
        assertEquals(
            listOf(MarkdownImageLink("a ![b", "https://example.com/b.png")),
            extractMarkdownHttpsImages("![a ![b](https://example.com/b.png)](https://example.com/a.png)"),
        )
        assertEquals(
            listOf(MarkdownImageLink("a", "https://example.com/x")),
            extractMarkdownHttpsImages("![a](<https://example.com/x> \"t\")"),
        )
    }

    @Test
    fun extractMarkdownHttpsImagesRejectsUnsafeOrMalformedHttpsUrls() {
        // isAllowedHttpsImageUrl is private in Round96Models.kt; exercise it via extractMarkdownHttpsImages.
        val rejected = listOf(
            "https://user:pass@example.com/a.png",
            "https://@example.com/a.png",
            "https://example.com/\u202Ea.png",
            "https://example.com/\u200Ba.png",
            "https://example.com/[bad",
        )
        for (url in rejected) {
            assertEquals(
                "Expected bare image rejection for: $url",
                emptyList<MarkdownImageLink>(),
                extractMarkdownHttpsImages("![a]($url)"),
            )
            assertEquals(
                "Expected angle image rejection for: $url",
                emptyList<MarkdownImageLink>(),
                extractMarkdownHttpsImages("![a](<$url>)"),
            )
        }
    }

    @Test
    fun redactUrlForDisplayRejectsUnsafeSchemesAndPreservesAllowedRedactions() {
        val unsafe = listOf(
            "javascript:alert(1)?token=x",
            "java\tscript:alert(1)",
            "data:text/html;base64,SECRET",
            "file:///Users/dev/.ssh/id_rsa",
            "blob:https://example.com/x",
            "about:blank",
        )
        for (raw in unsafe) {
            assertEquals("Expected [unsafe url] for: $raw", "[unsafe url]", redactUrlForDisplay(raw))
        }

        assertEquals("http://example.com:8080/p", redactUrlForDisplay("http://u:p@example.com:8080/p?q=1#f"))
        assertEquals("https://example.com/p", redactUrlForDisplay("https://u:p@example.com/p?q=1#f"))
        assertEquals("ws://example.com:9000/ws", redactUrlForDisplay("ws://u:p@example.com:9000/ws?t=1"))
        assertEquals("wss://example.com/ws", redactUrlForDisplay("wss://u:p@example.com/ws?t=1#h"))
        assertEquals("postgres://db.internal/app", redactUrlForDisplay("postgres://u:p@db.internal/app?sslmode=require"))
    }

    @Test
    fun resolveTerminalIncarnationIdReturnsIdOnlyForPrimaryHostAndMatchingHandle() {
        val hostKey = ClientKey.generate()
        val client = OrcaClient(
            PairingOffer("ws://127.0.0.1:1", "tok", hostKey.publicKey),
            post = { it() },
            onFailure = {},
            callTimeoutMs = 0L,
        )
        val primary = Host(null, "Mac")
        val remote = Host("srv-1", "Remote")
        val directory = BotDirectory(
            client = client,
            known = listOf(
                BotState(Bot(primary, "b1", "Primary Bot", paused = false, asksBeforeActing = false)),
                BotState(Bot(remote, "b2", "Remote Bot", paused = false, asksBeforeActing = false)),
            ),
            onChange = {},
        )
        val live = TerminalListResult(
            terminals = listOf(
                TerminalListRow(handle = "t-1", incarnationId = "inc-1"),
            ),
        )

        assertEquals("inc-1", resolveTerminalIncarnationId(directory, null, live, "t-1"))
        assertNull(resolveTerminalIncarnationId(directory, "srv-1", live, "t-1"))
        assertNull(resolveTerminalIncarnationId(null, null, live, "t-1"))
        assertNull(resolveTerminalIncarnationId(directory, null, live, "missing"))
        assertNull(resolveTerminalIncarnationId(directory, null, null, "t-1"))
    }

    private fun <T> timedUnder(limitMs: Long, label: String, block: () -> T): T {
        val start = System.nanoTime()
        val result = block()
        val elapsedMs = (System.nanoTime() - start) / 1_000_000L
        assertTrue("$label took ${elapsedMs}ms (limit ${limitMs}ms)", elapsedMs < limitMs)
        return result
    }
}
