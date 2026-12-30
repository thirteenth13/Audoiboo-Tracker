package org.audoiboo.tracker.plugin

import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Tolerant URI parser/resolver that handles unencoded spaces and non-ASCII characters
 * (such as Cyrillic slugs returned by legacy HTML pages or redirects) without silently
 * dropping the URL.
 */
internal object SafeUri {
    fun parse(raw: String): URI? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        runCatching { return URI(trimmed) }
        return runCatching { URI(encodeUnsafeChars(trimmed)) }.getOrNull()
    }

    fun resolve(baseUrl: String, raw: String?): String? {
        val cleaned = raw?.trim()?.replace("\\/", "/").orEmpty()
        if (cleaned.isBlank()) return null
        val base = parse(baseUrl) ?: return null
        runCatching { return base.resolve(cleaned).toString() }
        val encoded = encodeUnsafeChars(cleaned)
        return runCatching { base.resolve(encoded).toString() }.getOrNull()
    }

    internal fun encodeUnsafeChars(raw: String): String {
        val out = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when {
                ch == ' ' -> out.append("%20")
                ch.code < 0x20 || ch.code >= 0x7F || ch in UNSAFE_ASCII -> {
                    val bytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
                    for (b in bytes) {
                        out.append('%')
                        out.append(HEX[(b.toInt() shr 4) and 0xF])
                        out.append(HEX[b.toInt() and 0xF])
                    }
                }
                else -> out.append(ch)
            }
        }
        return out.toString()
    }

    private val UNSAFE_ASCII = setOf('<', '>', '"', '{', '}', '|', '\\', '^', '`', '[', ']')
    private val HEX = "0123456789ABCDEF".toCharArray()
}
