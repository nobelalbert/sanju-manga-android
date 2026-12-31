package com.sanju.manga.engine

import java.net.URI
import java.util.Locale

/**
 * Banking-safe URL allowlist, HTTPS enforcement, tracker blocking, and query sanitization.
 */
object UrlPolicy {

    private val IPV4_REGEX = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    private val ALLOWED_PORTAL_DOMAINS = setOf(
        "mangaplus.shueisha.co.jp",
        "shueisha.co.jp",
        "webtoons.com",
        "naver.net",
        "pstatic.net",
        "tapas.io",
        "viz.com",
        "comikey.com",
        "globalcomix.com",
        "kmanga.kodansha.com",
        "kodansha.com",
        "tappytoon.com",
        "mangadex.org",
        "anilist.co",
        "myanimelist.net",
        "kitsu.io",
        "archive.org",
        "jikan.moe",
        "cloudflare.com",
        "cloudfront.net",
        "akamaized.net",
        "fastly.net",
        "googleapis.com",
        "gstatic.com"
    )

    private val BLOCKED_TRACKER_DOMAINS = setOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "google-analytics.com",
        "googletagmanager.com",
        "adservice.google.com",
        "facebook.net",
        "taboola.com",
        "outbrain.com",
        "criteo.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "popads.net",
        "propellerads.com"
    )

    private val WHITESPACE_REGEX = Regex("""\s+""")

    /**
     * Validates that [url] is a strictly safe HTTPS URL with a valid public host.
     * Rejects non-HTTPS schemes, phishing userInfo ('@'), localhost, and private/local IP addresses.
     */
    fun isSafeHttpsUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 }) return false

        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return false
        }

        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        if (uri.rawUserInfo != null || uri.userInfo != null) return false
        if (uri.rawAuthority?.contains('@') == true) return false
        if (uri.port != -1 && uri.port !in 1..65535) return false

        val host = uri.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
        if (host.isEmpty()) return false
        if (isDisallowedHost(host)) return false

        return true
    }

    /**
     * Validates that [url] passes [isSafeHttpsUrl], is not a blocked tracker, and matches
     * one of the curated official manga/manhwa portals or their CDN/auth subdomains.
     */
    fun isAllowedPortalUrl(url: String?): Boolean {
        if (!isSafeHttpsUrl(url)) return false
        if (shouldBlockTrackerRequest(url)) return false

        val host = extractHost(url) ?: return false
        return ALLOWED_PORTAL_DOMAINS.any { domain -> hostMatchesDomain(host, domain) }
    }

    /**
     * Returns true if [url] targets a known advertising or tracking domain.
     */
    fun shouldBlockTrackerRequest(url: String?): Boolean {
        val host = extractHost(url) ?: return false
        return BLOCKED_TRACKER_DOMAINS.any { domain -> hostMatchesDomain(host, domain) }
    }

    /**
     * Trims, removes control characters, collapses repeated whitespace, and caps length at 120 chars.
     */
    fun sanitizeSearchQuery(query: String): String {
        val cleaned = buildString(query.length) {
            for (ch in query) {
                if (ch.code >= 0x20 || ch == '\t' || ch == '\n' || ch == '\r') {
                    append(ch)
                }
            }
        }
        return WHITESPACE_REGEX.replace(cleaned.trim(), " ")
            .take(120)
            .trim()
    }

    private fun extractHost(url: String?): String? {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return try {
            URI(trimmed).host?.lowercase(Locale.US)?.trimEnd('.')?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    private fun hostMatchesDomain(host: String, domain: String): Boolean {
        return host == domain || host.endsWith(".$domain")
    }

    private fun isDisallowedHost(host: String): Boolean {
        if (host == "localhost" ||
            host.endsWith(".localhost") ||
            host.endsWith(".local") ||
            host.endsWith(".internal")
        ) {
            return true
        }

        // Reject IPv6 literals (e.g. [::1], [fe80::1], [fc00::1]).
        if (host.startsWith("[") || host.contains(':')) {
            return true
        }

        // Require at least one dot (rejects bare intranet hostnames and integer IP encodings).
        if (!host.contains('.')) {
            return true
        }

        val ipv4Match = IPV4_REGEX.matchEntire(host)
        if (ipv4Match != null) {
            val a = ipv4Match.groupValues[1].toIntOrNull() ?: return true
            val b = ipv4Match.groupValues[2].toIntOrNull() ?: return true
            val c = ipv4Match.groupValues[3].toIntOrNull() ?: return true
            val d = ipv4Match.groupValues[4].toIntOrNull() ?: return true
            if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return true

            // Unspecified, private (RFC 1918), loopback, link-local, CGNAT, and multicast/reserved ranges.
            if (a == 0) return true
            if (a == 10) return true
            if (a == 127) return true
            if (a == 169 && b == 254) return true
            if (a == 172 && b in 16..31) return true
            if (a == 192 && b == 168) return true
            if (a == 100 && b in 64..127) return true
            if (a >= 224) return true
        }

        return false
    }
}
