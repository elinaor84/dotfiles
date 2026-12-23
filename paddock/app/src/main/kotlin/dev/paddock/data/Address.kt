package dev.paddock.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Where a linked computer's Rex answers: this device's own loopback, which the USB link ends at. */
const val USB_ADDRESS = "http://127.0.0.1:7297"

/**
 * The address of a Rex server from what was typed or scanned, or null if it isn't one.
 * It is always encrypted: what goes to it is a shell on someone's computer.
 */
fun remoteAddress(input: String): String? {
    val text = input.trim()
    if ("://" in text && !text.startsWith("https://", ignoreCase = true)) return null
    val url = (if ("://" in text) text else "https://$text").toHttpUrlOrNull() ?: return null
    if ('.' !in url.host || url.username.isNotEmpty()) return null
    return "https://${url.host}" + if (url.port == 443) "" else ":${url.port}"
}
