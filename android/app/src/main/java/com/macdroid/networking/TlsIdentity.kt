package com.macdroid.networking

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.macdroid.security.KeystoreHelper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Calendar
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

object TlsIdentity {
    private const val TAG = "TlsIdentity"
    private const val ALIAS = "DexoLinkTlsIdentityV2"
    private const val PREFS = "dexolink_tls_identity"
    private const val KEY_SOFT_PRIVATE = "soft_private_key"
    private const val KEY_SOFT_CERT = "soft_cert"
    private val PROTOCOLS = arrayOf("TLSv1.3", "TLSv1.2")

    @Volatile private var cachedContext: SSLContext? = null
    @Volatile private var cachedCert: X509Certificate? = null

    val trustAll: X509TrustManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {
            require(chain.isNotEmpty()) { "Peer sent no certificate" }
        }
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            require(chain.isNotEmpty()) { "Peer sent no certificate" }
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    @Synchronized
    fun sslContext(context: Context): SSLContext {
        cachedContext?.let { return it }
        val ctx = SSLContext.getInstance("TLS")
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        val keyStore = loadIdentityKeyStore(context)
        kmf.init(keyStore.first, keyStore.second)
        ctx.init(kmf.keyManagers, arrayOf<TrustManager>(trustAll), SecureRandom())
        cachedContext = ctx
        return ctx
    }

    fun localFingerprint(context: Context): String {
        val cert = cachedCert ?: run { sslContext(context); cachedCert } ?: return ""
        return fingerprint(cert)
    }

    fun fingerprint(cert: Certificate): String {
        return try {
            MessageDigest.getInstance("SHA-256").digest(cert.encoded).joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            ""
        }
    }

    fun serverSocket(context: Context, port: Int): SSLServerSocket {
        val socket = sslContext(context).serverSocketFactory.createServerSocket(port) as SSLServerSocket
        socket.enabledProtocols = supported(socket.supportedProtocols)
        socket.needClientAuth = true
        socket.reuseAddress = true
        return socket
    }

    fun clientSocket(context: Context, host: String, port: Int, timeoutMs: Int): SSLSocket {
        val socket = sslContext(context).socketFactory.createSocket() as SSLSocket
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        socket.enabledProtocols = supported(socket.supportedProtocols)
        socket.useClientMode = true
        socket.soTimeout = timeoutMs
        socket.startHandshake()
        return socket
    }

    private fun supported(available: Array<String>): Array<String> {
        val list = PROTOCOLS.filter { available.contains(it) }
        return if (list.isEmpty()) available else list.toTypedArray()
    }

    private fun loadIdentityKeyStore(context: Context): Pair<KeyStore, CharArray?> {
        try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias("DexoLinkTlsIdentity")) ks.deleteEntry("DexoLinkTlsIdentity")
            if (!ks.containsAlias(ALIAS)) {
                generateHardwareIdentity()
            }
            val cert = ks.getCertificate(ALIAS) as? X509Certificate
            if (cert != null && ks.getKey(ALIAS, null) != null) {
                val now = Date()
                if (cert.notAfter.after(now)) {
                    cachedCert = cert
                    return Pair(ks, null)
                }
                ks.deleteEntry(ALIAS)
                generateHardwareIdentity()
                (ks.getCertificate(ALIAS) as? X509Certificate)?.let { cachedCert = it; return Pair(ks, null) }
            }
        } catch (e: Exception) {
            Log.w(TAG, "AndroidKeyStore identity unavailable, using software identity: ${e.message}")
        }
        return softwareIdentity(context)
    }

    private fun generateHardwareIdentity() {
        val start = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        val end = Calendar.getInstance().apply { add(Calendar.YEAR, 20) }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
            .setCertificateSubject(X500Principal("CN=DexoLink Android, O=DexoLink"))
            .setCertificateSerialNumber(BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE))
            .setCertificateNotBefore(start.time)
            .setCertificateNotAfter(end.time)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(spec)
            generateKeyPair()
        }
    }

    private fun softwareIdentity(context: Context): Pair<KeyStore, CharArray?> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var privateKey: PrivateKey? = null
        var cert: X509Certificate? = null
        try {
            val encKey = prefs.getString(KEY_SOFT_PRIVATE, null)
            val encCert = prefs.getString(KEY_SOFT_CERT, null)
            if (encKey != null && encCert != null) {
                val keyBytes = Base64.decode(KeystoreHelper.decrypt(encKey) ?: "", Base64.NO_WRAP)
                val certBytes = Base64.decode(KeystoreHelper.decrypt(encCert) ?: "", Base64.NO_WRAP)
                privateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(keyBytes))
                cert = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(certBytes)) as X509Certificate
                if (cert.notAfter.before(Date())) { privateKey = null; cert = null }
            }
        } catch (e: Exception) {
            privateKey = null
            cert = null
        }
        if (privateKey == null || cert == null) {
            val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
            val pair = kpg.generateKeyPair()
            cert = SelfSignedCertificate.create(pair, "CN=DexoLink Android, O=DexoLink")
            privateKey = pair.private
            prefs.edit()
                .putString(KEY_SOFT_PRIVATE, KeystoreHelper.encrypt(Base64.encodeToString(privateKey.encoded, Base64.NO_WRAP)))
                .putString(KEY_SOFT_CERT, KeystoreHelper.encrypt(Base64.encodeToString(cert.encoded, Base64.NO_WRAP)))
                .apply()
        }
        val password = "dexolink".toCharArray()
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null) }
        ks.setKeyEntry(ALIAS, privateKey, password, arrayOf(cert))
        cachedCert = cert
        return Pair(ks, password)
    }
}

object SelfSignedCertificate {
    private val OID_ECDSA_SHA256 = byteArrayOf(0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)
    private val OID_CN = byteArrayOf(0x55, 0x04, 0x03)
    private val OID_O = byteArrayOf(0x55, 0x04, 0x0A)

    fun create(pair: KeyPair, subject: String, validYears: Int = 20): X509Certificate {
        val serial = BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE)
        val notBefore = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }.time
        val notAfter = Calendar.getInstance().apply { add(Calendar.YEAR, validYears) }.time
        val name = encodeName(subject)
        val algId = sequence(oid(OID_ECDSA_SHA256))
        val spki = pair.public.encoded
        val tbs = sequence(
            explicit(0, integer(BigInteger.valueOf(2))),
            integer(serial),
            algId,
            name,
            sequence(utcTime(notBefore), utcTime(notAfter)),
            name,
            spki
        )
        val sig = Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(tbs) }.sign()
        val cert = sequence(tbs, algId, bitString(sig))
        return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(cert)) as X509Certificate
    }

    private fun encodeName(dn: String): ByteArray {
        val rdns = dn.split(",").map { it.trim() }.filter { it.contains("=") }.map { part ->
            val (k, v) = part.split("=", limit = 2)
            val oidBytes = if (k.trim().equals("O", ignoreCase = true)) OID_O else OID_CN
            set(sequence(oid(oidBytes), utf8(v.trim())))
        }
        return sequence(*rdns.toTypedArray())
    }

    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 0x80 -> out.write(len)
            len < 0x100 -> { out.write(0x81); out.write(len) }
            len < 0x10000 -> { out.write(0x82); out.write(len shr 8); out.write(len and 0xFF) }
            else -> { out.write(0x83); out.write(len shr 16); out.write((len shr 8) and 0xFF); out.write(len and 0xFF) }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun sequence(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun explicit(n: Int, content: ByteArray) = tlv(0xA0 or n, content)
    private fun oid(bytes: ByteArray) = tlv(0x06, bytes)
    private fun utf8(s: String) = tlv(0x0C, s.toByteArray(Charsets.UTF_8))
    private fun integer(v: BigInteger) = tlv(0x02, v.toByteArray())
    private fun bitString(bytes: ByteArray) = tlv(0x03, byteArrayOf(0) + bytes)
    private fun utcTime(d: Date): ByteArray {
        val f = java.text.SimpleDateFormat("yyMMddHHmmss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        return tlv(0x17, f.format(d).toByteArray(Charsets.US_ASCII))
    }
}
