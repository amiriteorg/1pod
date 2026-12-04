package app.onepod.core

import kotlin.test.Test
import kotlin.test.assertEquals

// New on Android: the query encoding, checked against what URLComponents gives on macOS 27.
class WebTests {
    @Test fun testQueryItemsAreEncodedAsFoundationEncodesThem() {
        val value = "a b+c&d=e/f?g#h'i(j)k*l!m\$n,o;p:q@r~s_t-u.v%w\"x<y>z[1]2{3}4|5\\6^7`8 é ü 日本"
        assertEquals(
            "q=a%20b+c%26d%3De/f?g%23h'i(j)k*l!m\$n,o;p:q@r~s_t-u.v%25w%22x%3Cy%3Ez%5B1%5D2%7B3%7D4%7C5%5C6%5E7%608%20%C3%A9%20%C3%BC%20%E6%97%A5%E6%9C%AC",
            queryString(listOf("q" to value)),
        )
        assertEquals(
            "query=artist:%22A%20B%22%20AND%20release:%22C%22&fmt=json",
            queryString(listOf("query" to "artist:\"A B\" AND release:\"C\"", "fmt" to "json")),
        )
    }
}
