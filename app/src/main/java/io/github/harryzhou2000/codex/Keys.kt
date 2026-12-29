package io.github.harryzhou2000.codex

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.jcraft.jsch.Identity
import com.jcraft.jsch.JSch
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val STORE = "AndroidKeyStore"
private const val ALGORITHM = "ecdsa-sha2-nistp256"
private fun sshFields(vararg fields: ByteArray) = ByteArrayOutputStream().apply {
    val stream = DataOutputStream(this)
    fields.forEach { stream.writeInt(it.size); stream.write(it) }
}.toByteArray()

/** JCA performs the signature. Only the public point and SSH wire framing leave Keystore. */
class DeviceIdentity(private val alias: String, private val publicKey: ECPublicKey, private val privateKey: PrivateKey) : Identity {
    override fun getName() = alias
    override fun getAlgName() = ALGORITHM
    override fun isEncrypted() = false
    override fun setPassphrase(passphrase: ByteArray?) = true
    override fun clear() = Unit
    override fun getPublicKeyBlob(): ByteArray {
        fun coordinate(bytes: ByteArray) = (ByteArray(32) + bytes).takeLast(32).toByteArray()
        val point = byteArrayOf(4) + coordinate(publicKey.w.affineX.toByteArray()) + coordinate(publicKey.w.affineY.toByteArray())
        return sshFields(ALGORITHM.toByteArray(), "nistp256".toByteArray(), point)
    }
    override fun getSignature(data: ByteArray): ByteArray {
        val encoded = Signature.getInstance("SHA256withECDSA").run {
            initSign(privateKey)
            update(data)
            sign()
        }
        // A P-256 DER signature has two short-form, positive INTEGER fields.
        val input = encoded.inputStream()
        check(input.read() == 0x30 && input.read() == input.available())
        fun integer(): ByteArray {
            check(input.read() == 2)
            val n = input.read()
            require(n in 1..33)
            return ByteArray(n).also { check(input.read(it) == n) }
        }
        val pair = sshFields(integer(), integer())
        check(input.available() == 0)
        return sshFields(ALGORITHM.toByteArray(), pair)
    }
}

class Keys(context: Context, private val previousHosts: List<Host> = emptyList()) {
    private companion object {
        const val SHARED_ALIAS = "device-key-alias"
        const val DEVICE = "codex.device"
        val creationLock = Any()
    }
    private val store get() = KeyStore.getInstance(STORE).apply { load(null) }
    private val prefs = context.getSharedPreferences("wrapped-keys", Context.MODE_PRIVATE)
    private fun legacy(id: String) = "remote.$id"
    private fun wrap(id: String) = "wrap.$id"

    // Keystore signing keys cannot be exported or renamed. Adopt the most
    // recently used saved device key in place and remember that choice once.
    private fun deviceAlias(keys: KeyStore): String {
        prefs.getString(SHARED_ALIAS, null)?.let { return it }
        val selected = previousHosts.firstOrNull {
            it.legacyDeviceKey && !it.imported && keys.containsAlias(legacy(it.id))
        }?.let { legacy(it.id) } ?: DEVICE
        check(prefs.edit().putString(SHARED_ALIAS, selected).commit()) { "Unable to save the device key selection" }
        return selected
    }

    private fun identity(keys: KeyStore, name: String) =
        DeviceIdentity(name, keys.getCertificate(name).publicKey as ECPublicKey, keys.getKey(name, null) as PrivateKey)

    private fun deviceIdentity(): DeviceIdentity = synchronized(creationLock) {
        val keys = store
        val name = deviceAlias(keys)
        if (!keys.containsAlias(name)) {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).apply {
                initialize(KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256).setUnlockedDeviceRequired(true).build())
                generateKeyPair()
            }
        }
        identity(keys, name)
    }
    fun publicLine() = "$ALGORITHM ${deviceIdentity().publicKeyBlob.base64()} codex-android"

    fun import(id: String, bytes: ByteArray) {
        try {
            require(bytes.size in 48..65536) { "Select an OpenSSH private key (up to 64 KiB)" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val secret = (store.getKey(wrap(id), null) as? SecretKey) ?: KeyGenerator.getInstance("AES", STORE).run {
                init(KeyGenParameterSpec.Builder(wrap(id), KeyProperties.PURPOSE_DECRYPT or KeyProperties.PURPOSE_ENCRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).setUnlockedDeviceRequired(true).build())
                generateKey()
            }
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            check(cipher.iv.size == 12)
            prefs.edit().putString(id, (cipher.iv + cipher.doFinal(bytes)).base64()).apply()
        } finally { bytes.fill(0) }
    }

    fun attach(ssh: JSch, host: Host, passphrase: ByteArray) {
        try {
            if (!host.imported) {
                val shared = deviceIdentity()
                ssh.addIdentity(shared, null)
                // Older profiles can still log in while their authorized_keys
                // files are migrated. Never create another per-profile pair.
                val old = legacy(host.id)
                if (host.legacyDeviceKey && host.fingerprint.isNotBlank() && old != shared.name) {
                    val keys = store
                    if (keys.containsAlias(old)) ssh.addIdentity(identity(keys, old), null)
                }
                return
            }
            val data = Base64.getDecoder().decode(requireNotNull(prefs.getString(host.id, null)))
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, store.getKey(wrap(host.id), null), GCMParameterSpec(128, data, 0, 12))
            val bytes = cipher.doFinal(data, 12, data.size - 12)
            try {
                ssh.addIdentity(host.id, bytes, null, passphrase.takeIf { it.isNotEmpty() })
                require(ssh.identityRepository.identities.none { it.isEncrypted }) { "Check key type and passphrase" }
            } finally { bytes.fill(0) }
        } finally { passphrase.fill(0) }
    }

    fun delete(id: String) = synchronized(creationLock) {
        prefs.edit().remove(id).apply()
        val keys = store
        val shared = deviceAlias(keys)
        for (name in listOf(legacy(id), wrap(id))) {
            if (name != shared && keys.containsAlias(name)) keys.deleteEntry(name)
        }
    }
}
