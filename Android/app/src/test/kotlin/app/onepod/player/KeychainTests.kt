package app.onepod.player

import app.onepod.core.CloudAccount
import app.onepod.core.FeedLogin
import app.onepod.core.ServerAccount
import app.onepod.core.ServerKind
import app.onepod.core.stableName
import java.io.File
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeychainTests {
    @Test
    fun anItemIsKeptSealedAndReadBack() {
        val folder = temporaryFolder()
        val keychain = testKeychain(folder)
        assertNull(keychain.load("app.1pod.player.nextcloud", "account"))
        keychain.save("app.1pod.player.nextcloud", "account", "app-pass-123".toByteArray())
        assertArrayEquals("app-pass-123".toByteArray(), keychain.load("app.1pod.player.nextcloud", "account"))
        // On disk it is neither the secret nor its name.
        val files = folder.listFiles()!!.toList()
        assertEquals(1, files.size)
        assertTrue(files[0].name.matches(Regex("[0-9a-f]+\\.item")))
        assertFalse(String(files[0].readBytes(), Charsets.ISO_8859_1).contains("app-pass"))
        // Saving again replaces it.
        keychain.save("app.1pod.player.nextcloud", "account", "second".toByteArray())
        assertArrayEquals("second".toByteArray(), keychain.load("app.1pod.player.nextcloud", "account"))
        assertEquals(1, folder.listFiles()!!.size)
        keychain.delete("app.1pod.player.nextcloud", "account")
        assertNull(keychain.load("app.1pod.player.nextcloud", "account"))
    }

    @Test
    fun anItemOpensOnlyWithItsKeyAndUnderItsName() {
        val folder = temporaryFolder()
        val key = testKey()
        testKeychain(folder, key).save("one", "account", "first secret".toByteArray())
        testKeychain(folder, key).save("two", "account", "second secret".toByteArray())
        // Another phone's key, or a key that was lost, opens nothing.
        assertNull(testKeychain(folder).load("one", "account"))
        // One item's file put in another's place does not open as that one.
        val keychain = testKeychain(folder, key)
        val one = File(folder, stableName("one\naccount") + ".item")
        val two = File(folder, stableName("two\naccount") + ".item")
        assertTrue(one.isFile && two.isFile)
        one.copyTo(two, overwrite = true)
        assertNull(keychain.load("two", "account"))
        assertArrayEquals("first secret".toByteArray(), keychain.load("one", "account"))
        // A damaged file opens as nothing.
        val bytes = one.readBytes()
        bytes[bytes.size - 1] = (bytes[bytes.size - 1].toInt() xor 1).toByte()
        one.writeBytes(bytes)
        assertNull(keychain.load("one", "account"))
    }

    @Test
    fun theTwoAccountsAreKeptApart() {
        val keychain = testKeychain()
        val cloud = CloudKeychain(keychain)
        val server = ServerKeychain(keychain)
        val account = CloudAccount(server = "https://cloud.example.org", user = "ann", appPassword = "xyz")
        val made = ServerAccount.of("https://music.example.org", "ann", "secret", "abcdef123456")!!
        cloud.save(account)
        server.save(made)
        assertEquals(account, cloud.load())
        assertEquals(made, server.load())
        // The password itself is never what is kept.
        assertFalse(String(keychain.load("app.1pod.player.musicserver", "account")!!).contains("secret"))
        cloud.delete()
        assertNull(cloud.load())
        assertEquals(made, server.load())
        server.delete()
        assertNull(server.load())
    }

    @Test
    fun anAccountKeptByAnEarlierVersionStillOpens() {
        val keychain = testKeychain()
        // As 1.5 wrote it, from before there were servers of other kinds.
        val saved = """{"server":"https://music.example.org","user":"ann","token":"26719a1196d2a940705a59634eb18eab","salt":"abcdef123456"}"""
        keychain.save("app.1pod.player.musicserver", "account", saved.toByteArray())
        val account = ServerKeychain(keychain).load()!!
        assertEquals(ServerKind.subsonic, account.kind)
        assertEquals("https://music.example.org", account.server)
        assertEquals("26719a1196d2a940705a59634eb18eab", account.token)
        assertNull(account.addresses)
        keychain.save("app.1pod.player.nextcloud", "account", """{"server":"https://cloud.example.org","user":"ann","appPassword":"xyz"}""".toByteArray())
        assertEquals(CloudAccount(server = "https://cloud.example.org", user = "ann", appPassword = "xyz"), CloudKeychain(keychain).load())
    }

    @Test
    fun oneValueIsKeptUnderItsService() {
        val keychain = testKeychain()
        val logins = MapSerializer(String.serializer(), FeedLogin.serializer())
        val item = KeychainItem(keychain, "app.1pod.player.feeds", logins)
        assertNull(item.load())
        val kept = mapOf("https://feeds.example.org/a.xml" to FeedLogin(user = "ann", password = "p"))
        item.save(kept)
        assertEquals(kept, item.load())
        assertNull(KeychainItem(keychain, "app.1pod.player.audiobookshelf", logins).load())
        // One that cannot be read as what it should be is as none.
        keychain.save("app.1pod.player.feeds", "account", "[]".toByteArray())
        assertNull(item.load())
        item.delete()
        assertNull(keychain.load("app.1pod.player.feeds", "account"))
    }
}
