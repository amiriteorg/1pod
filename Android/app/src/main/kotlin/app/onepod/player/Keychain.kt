package app.onepod.player

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import app.onepod.core.stableName
import app.onepod.core.storedJson
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.KSerializer

/**
 * The phone's keychain, for the few secrets the app keeps: the Nextcloud app password, the keys of
 * the music server and Audiobookshelf, and private podcasts' names and passwords. Each item is a small file in `noBackupFilesDir`, sealed with AES-GCM under
 * a key that lives in the Android Keystore. That key cannot be read out or taken off the phone, and
 * neither it nor the files are part of any backup, so a secret stays on this device only, as the
 * iPhone keeps it with `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`. Like that, an item can
 * be read once the phone has been unlocked after starting, so playback goes on with the screen
 * locked.
 *
 * An item is named by its service and account, as a generic password is in the keychain. Its file
 * name is a hash of those, and they are bound into the seal, so one item's file cannot stand in for
 * another's.
 */
class Keychain internal constructor(
    private val directory: File,
    /** The sealing key. In the app it is the Keystore's; tests hand in one of their own. */
    private val key: () -> SecretKey,
) {
    fun save(service: String, account: String, data: ByteArray) {
        try {
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.ENCRYPT_MODE, key())
            cipher.updateAAD(label(service, account))
            val sealed = cipher.doFinal(data)
            val iv = cipher.iv
            if (iv.size != ivLength) return
            directory.mkdirs()
            val temporary = File.createTempFile("item", ".tmp", directory)
            try {
                FileOutputStream(temporary).use { out ->
                    out.write(version)
                    out.write(iv)
                    out.write(sealed)
                    out.fd.sync()
                }
                if (!temporary.renameTo(file(service, account))) temporary.delete()
            } finally {
                if (temporary.exists()) temporary.delete()
            }
        } catch (_: Exception) {
            // As SecItemAdd's result is not looked at: the item is simply not kept.
        }
    }

    /** The item's bytes, or null when there is none or it cannot be opened with this phone's key. */
    fun load(service: String, account: String): ByteArray? {
        return try {
            val bytes = file(service, account).takeIf { it.isFile }?.readBytes() ?: return null
            if (bytes.size < 1 + ivLength + tagBits / 8 || bytes[0].toInt() != version) return null
            val cipher = Cipher.getInstance(transformation)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(tagBits, bytes, 1, ivLength))
            cipher.updateAAD(label(service, account))
            cipher.doFinal(bytes, 1 + ivLength, bytes.size - 1 - ivLength)
        } catch (_: Exception) {
            null
        }
    }

    fun delete(service: String, account: String) {
        file(service, account).delete()
    }

    private fun file(service: String, account: String): File = File(directory, stableName(service + "\n" + account) + ".item")

    private fun label(service: String, account: String): ByteArray = (service + "\u0000" + account).toByteArray(Charsets.UTF_8)

    companion object {
        private const val transformation = "AES/GCM/NoPadding"
        private const val version = 1
        private const val ivLength = 12
        private const val tagBits = 128
        private const val alias = "app.onepod.player.keychain"
        private val keyLock = Any()

        /** The keychain in the app's files that are never backed up, sealed by a key in the Android Keystore. */
        fun of(context: Context): Keychain = Keychain(File(context.noBackupFilesDir, "keychain")) { keystoreKey() }

        private fun keystoreKey(): SecretKey = synchronized(keyLock) {
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            (store.getKey(alias, null) as? SecretKey)?.let { return it }
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            generator.init(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generator.generateKey()
        }
    }
}

/** One value kept in the keychain, on this device only, and in no backup that leaves it. */
internal class KeychainItem<Value>(
    private val keychain: Keychain,
    /** What it is kept under, such as "app.1pod.player.feeds". */
    private val service: String,
    private val serializer: KSerializer<Value>,
) {
    fun save(value: Value) {
        keychain.save(service, "account", storedJson.encodeToString(serializer, value).toByteArray(Charsets.UTF_8))
    }

    fun load(): Value? {
        val data = keychain.load(service, "account") ?: return null
        return try {
            storedJson.decodeFromString(serializer, String(data, Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    fun delete() {
        keychain.delete(service, "account")
    }
}
