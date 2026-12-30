package com.sanju.manga

import com.sanju.manga.engine.UrlPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlPolicyTest {

    @Test
    fun isSafeHttpsUrlAcceptsValidPublicHttpsUrls() {
        assertTrue(UrlPolicy.isSafeHttpsUrl("https://mangaplus.shueisha.co.jp/titles/100020"))
        assertTrue(UrlPolicy.isSafeHttpsUrl("https://www.webtoons.com/en/fantasy/tower-of-god/list?title_no=95"))
        assertTrue(UrlPolicy.isSafeHttpsUrl("https://api.mangadex.org/manga"))
    }

    @Test
    fun isSafeHttpsUrlRejectsInsecureSchemesPhishingAndLocalHosts() {
        // Non-HTTPS schemes
        assertFalse(UrlPolicy.isSafeHttpsUrl("http://mangadex.org/manga"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("file:///etc/passwd"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("content://com.android.providers.downloads/1"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("javascript:alert(1)"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("data:text/html,<script>alert(1)</script>"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("intent://scan/#Intent;scheme=zxing;end"))

        // Phishing userInfo '@' URLs
        assertFalse(UrlPolicy.isSafeHttpsUrl("https://mangaplus.shueisha.co.jp@evil.example/viewer"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("https://user:pass@mangadex.org/title/1"))

        // Localhost and private IP ranges
        assertFalse(UrlPolicy.isSafeHttpsUrl("https://localhost/admin"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("https://127.0.0.1/secret"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("https://192.168.1.1/router"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("https://10.0.0.5/internal"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("https://172.16.0.10/internal"))
        assertFalse(UrlPolicy.isSafeHttpsUrl("https://[::1]/local"))

        // Null / blank
        assertFalse(UrlPolicy.isSafeHttpsUrl(null))
        assertFalse(UrlPolicy.isSafeHttpsUrl("   "))
    }

    @Test
    fun isAllowedPortalUrlAllowsOfficialPortalsAndRejectsUntrustedDomains() {
        assertTrue(UrlPolicy.isAllowedPortalUrl("https://mangaplus.shueisha.co.jp/updates"))
        assertTrue(UrlPolicy.isAllowedPortalUrl("https://www.webtoons.com/en/"))
        assertTrue(UrlPolicy.isAllowedPortalUrl("https://tapas.io/comics"))
        assertTrue(UrlPolicy.isAllowedPortalUrl("https://www.viz.com/shonenjump"))
        assertTrue(UrlPolicy.isAllowedPortalUrl("https://comikey.com/comics/"))
        assertTrue(UrlPolicy.isAllowedPortalUrl("https://kmanga.kodansha.com/"))
        assertTrue(UrlPolicy.isAllowedPortalUrl("https://cdn.cloudfront.net/chapter/1.webp"))
        assertTrue(UrlPolicy.isAllowedPortalUrl("https://fonts.gstatic.com/s/roboto/v30.woff2"))

        // Lookalike and unapproved hosts must be rejected
        assertFalse(UrlPolicy.isAllowedPortalUrl("https://evilwebtoons.com/en/"))
        assertFalse(UrlPolicy.isAllowedPortalUrl("https://webtoons.com.attacker.org/en/"))
        assertFalse(UrlPolicy.isAllowedPortalUrl("https://random-untrusted-site.example/manga"))
        assertFalse(UrlPolicy.isAllowedPortalUrl("http://mangaplus.shueisha.co.jp/updates"))
    }

    @Test
    fun shouldBlockTrackerRequestIdentifiesAdAndAnalyticsDomains() {
        assertTrue(UrlPolicy.shouldBlockTrackerRequest("https://googleads.g.doubleclick.net/pagead/ads"))
        assertTrue(UrlPolicy.shouldBlockTrackerRequest("https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js"))
        assertTrue(UrlPolicy.shouldBlockTrackerRequest("https://www.google-analytics.com/g/collect"))
        assertTrue(UrlPolicy.shouldBlockTrackerRequest("https://www.googletagmanager.com/gtm.js"))
        assertTrue(UrlPolicy.shouldBlockTrackerRequest("https://connect.facebook.net/en_US/fbevents.js"))
        assertTrue(UrlPolicy.shouldBlockTrackerRequest("https://cdn.taboola.com/libtrc/loader.js"))
        assertTrue(UrlPolicy.shouldBlockTrackerRequest("https://widgets.outbrain.com/outbrain.js"))
        assertTrue(UrlPolicy.shouldBlockTrackerRequest("https://gum.criteo.com/sync"))
        assertTrue(UrlPolicy.shouldBlockTrackerRequest("https://popads.net/pop.js"))
        assertTrue(UrlPolicy.shouldBlockTrackerRequest("https://propellerads.com/tag.js"))

        assertFalse(UrlPolicy.shouldBlockTrackerRequest("https://mangadex.org/title/abc"))
        assertFalse(UrlPolicy.shouldBlockTrackerRequest("https://www.webtoons.com/en/"))
        assertFalse(UrlPolicy.shouldBlockTrackerRequest(null))
    }

    @Test
    fun sanitizeSearchQueryTrimsCollapsesWhitespaceAndCapsAt120Chars() {
        assertEquals(
            "Solo Leveling Ragnarok",
            UrlPolicy.sanitizeSearchQuery("   Solo   Leveling\t\nRagnarok   ")
        )

        val longQuery = "a".repeat(200)
        val sanitized = UrlPolicy.sanitizeSearchQuery(longQuery)
        assertEquals(120, sanitized.length)
    }
}
