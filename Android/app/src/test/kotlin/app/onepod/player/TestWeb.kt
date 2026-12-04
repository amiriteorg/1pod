package app.onepod.player

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.URI
import java.net.URL
import java.net.URLStreamHandler
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.Certificate
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

// What the JVM tests of the app's network classes stand on. Nothing here is in the app.

/**
 * TLS for the stand-in servers: a certificate authority made for the tests, and a certificate for
 * localhost and 127.0.0.1 signed by it. Made once per run with the JDK's keytool, in a fresh
 * temporary folder. The tests' client trusts that authority and nothing else.
 */
object TestTLS {
    private const val password = "stand-in"

    val directory: File by lazy { make() }

    /** What the client trusts: the test authority only. */
    val trust: SSLContext by lazy {
        val store = KeyStore.getInstance("PKCS12").apply { load(null) }
        store.setCertificateEntry("ca", load(File(directory, "ca.p12")).getCertificate("ca"))
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        SSLContext.getInstance("TLS").apply { init(null, factory.trustManagers, null) }
    }

    /** What the in-process stand-ins present: the localhost certificate and its chain. */
    val server: SSLContext by lazy {
        val factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(load(File(directory, "leaf.p12")), password.toCharArray())
        }
        SSLContext.getInstance("TLS").apply { init(factory.keyManagers, null, null) }
    }

    /** The chain and the key as PEM files, for a stand-in run by Python. */
    val certificatePEM: File get() = File(directory, "chain.pem")
    val keyPEM: File get() = File(directory, "key.pem")

    private fun load(file: File): KeyStore = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, password.toCharArray()) } }

    private fun make(): File {
        val dir = Files.createTempDirectory("1pod-tls").toFile()
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        fun run(vararg arguments: String) {
            val process = ProcessBuilder(listOf(keytool) + arguments).directory(dir).redirectErrorStream(true).start()
            val output = process.inputStream.readBytes().toString(Charsets.UTF_8)
            check(process.waitFor(60, TimeUnit.SECONDS) && process.exitValue() == 0) { "keytool ${arguments.first()} failed: $output" }
        }
        val common = arrayOf("-storetype", "PKCS12", "-storepass", password, "-keypass", password)
        run("-genkeypair", "-alias", "ca", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=1Pod test authority",
            "-ext", "bc:c", "-validity", "3", "-keystore", "ca.p12", *common)
        run("-genkeypair", "-alias", "leaf", "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=localhost",
            "-validity", "3", "-keystore", "leaf.p12", *common)
        run("-certreq", "-alias", "leaf", "-keystore", "leaf.p12", "-file", "leaf.csr", *common)
        run("-gencert", "-alias", "ca", "-keystore", "ca.p12", "-infile", "leaf.csr", "-outfile", "leaf.pem", "-rfc",
            "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-ext", "EKU=serverAuth", "-validity", "3", *common)
        run("-exportcert", "-alias", "ca", "-keystore", "ca.p12", "-file", "ca.pem", "-rfc", *common)
        run("-importcert", "-alias", "ca", "-file", "ca.pem", "-keystore", "leaf.p12", "-noprompt", *common)
        run("-importcert", "-alias", "leaf", "-file", "leaf.pem", "-keystore", "leaf.p12", *common)
        val leaf = load(File(dir, "leaf.p12"))
        val key = leaf.getKey("leaf", password.toCharArray())
        fun pem(kind: String, bytes: ByteArray) =
            "-----BEGIN $kind-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(bytes) + "\n-----END $kind-----\n"
        val chain: Array<Certificate> = leaf.getCertificateChain("leaf")
        File(dir, "chain.pem").writeText(chain.joinToString("") { pem("CERTIFICATE", it.encoded) })
        File(dir, "key.pem").writeText(pem("PRIVATE KEY", key.encoded))
        return dir
    }
}

/**
 * The tests' HTTPS. Installed as the handler for `https:` addresses, so the app's own request code
 * runs as it is. A request to localhost goes over real TLS, trusting only [TestTLS]. A request to a
 * host with canned replies is answered from those, so nothing reaches MusicBrainz, Wikidata, the
 * Cover Art Archive or the podcast directory. A request anywhere else fails, and is noted.
 */
object TestWeb {
    class Sent(val method: String, val url: String, val headers: Map<String, String>, val body: ByteArray?, val useCaches: Boolean) {
        /** When it was sent, in milliseconds since 1970. */
        val at: Long = System.currentTimeMillis()
        val host: String get() = URI(url).host
        val path: String get() = URI(url).rawPath
        fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        override fun toString(): String = "$method $url"
    }

    class Canned(val status: Int, val body: ByteArray = ByteArray(0), val contentType: String? = null)

    val sent = CopyOnWriteArrayList<Sent>()

    /** Replies by host, for the hosts the tests must not reach. */
    val canned = ConcurrentHashMap<String, (Sent) -> Canned>()

    private val client: HttpClient by lazy {
        HttpClient.newBuilder()
            .sslContext(TestTLS.trust)
            // Connection follows redirects itself, as HttpURLConnection does, so each one is noted.
            .followRedirects(HttpClient.Redirect.NEVER)
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .build()
    }

    @Volatile
    private var installed = false

    fun install() {
        synchronized(this) {
            if (installed) return
            URL.setURLStreamHandlerFactory { protocol -> if (protocol == "https") Handler else null }
            installed = true
        }
    }

    fun reset() {
        sent.clear()
        canned.clear()
    }

    private object Handler : URLStreamHandler() {
        override fun openConnection(url: URL) = Connection(url)
        override fun getDefaultPort() = 443
    }

    private class Answer(val status: Int, val headers: Map<String, List<String>>, val stream: InputStream)

    /** HttpURLConnection over the JDK's HttpClient, which also sends WebDAV's methods. */
    private class Connection(address: URL) : HttpsURLConnection(address) {
        private val properties = LinkedHashMap<String, String>()
        private var output: ByteArrayOutputStream? = null
        private var answer: Answer? = null

        override fun setRequestMethod(method: String) {
            this.method = method
        }

        override fun setRequestProperty(key: String, value: String?) {
            if (value == null) properties.remove(key) else properties[key] = value
        }

        override fun addRequestProperty(key: String, value: String?) = setRequestProperty(key, value)
        override fun getRequestProperty(key: String): String? = properties[key]

        override fun getOutputStream(): OutputStream = output ?: ByteArrayOutputStream().also { output = it }

        override fun connect() {
            answer()
        }

        override fun disconnect() {
            try {
                answer?.stream?.close()
            } catch (_: IOException) {
            }
        }

        override fun usingProxy() = false
        override fun getCipherSuite() = "TLS"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()

        override fun getResponseCode(): Int = answer().status

        override fun getInputStream(): InputStream {
            val answer = answer()
            if (answer.status == 404 || answer.status == 410) throw FileNotFoundException(url.toString())
            if (answer.status >= 400) throw IOException("Server returned HTTP response code: ${answer.status} for URL: $url")
            return answer.stream
        }

        override fun getErrorStream(): InputStream? = answer?.takeIf { it.status >= 400 }?.stream

        override fun getHeaderField(name: String?): String? =
            name?.let { key -> answer().headers.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value?.firstOrNull() }

        override fun getHeaderFields(): Map<String, List<String>> = answer().headers

        @Synchronized
        private fun answer(): Answer {
            answer?.let { return it }
            var made = ask()
            // As HttpURLConnection does while instanceFollowRedirects is on: a redirect to HTTPS is
            // followed, and after a 303, or a 301 or 302 answering a POST, the new address is asked with GET.
            var hops = 0
            while (instanceFollowRedirects && made.status in setOf(301, 302, 303, 307, 308) && hops < 20) {
                val location = made.headers.entries.firstOrNull { it.key.equals("Location", ignoreCase = true) }?.value?.firstOrNull() ?: break
                val next = URL(url, location)
                if (next.protocol != "https") break
                made.stream.close()
                if (made.status == 303 || made.status in setOf(301, 302) && method == "POST") {
                    method = "GET"
                    output = null
                }
                url = next
                made = ask()
                hops += 1
            }
            answer = made
            connected = true
            return made
        }

        private fun ask(): Answer {
            val sent = Sent(method, url.toString(), LinkedHashMap(properties), output?.toByteArray(), useCaches)
            TestWeb.sent += sent
            return when {
                canned.containsKey(sent.host) -> {
                    val reply = canned.getValue(sent.host)(sent)
                    val headers = buildMap {
                        put("Content-Length", listOf(reply.body.size.toString()))
                        reply.contentType?.let { put("Content-Type", listOf(it)) }
                    }
                    Answer(reply.status, headers, ByteArrayInputStream(reply.body))
                }
                sent.host == "localhost" || sent.host == "127.0.0.1" -> send(sent)
                else -> throw IOException("The tests reach no other host: ${sent.host}")
            }
        }

        private fun send(sent: Sent): Answer {
            val request = HttpRequest.newBuilder(URI(sent.url))
                .method(method, sent.body?.let { HttpRequest.BodyPublishers.ofByteArray(it) } ?: HttpRequest.BodyPublishers.noBody())
                .timeout(Duration.ofMillis(readTimeout.takeIf { it > 0 }?.toLong() ?: 30_000L))
            for ((name, value) in properties) request.header(name, value)
            val response = try {
                client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream())
            } catch (interrupted: InterruptedException) {
                throw IOException(interrupted)
            }
            return Answer(response.statusCode(), response.headers().map(), response.body())
        }
    }
}

/** A thread that plays the main thread, and a scope on it, as the app's classes run on. */
class TestMain : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "test-main").apply { isDaemon = true } }
    private val dispatcher = executor.asCoroutineDispatcher()
    val scope = CoroutineScope(SupervisorJob() + dispatcher)

    fun <T> run(block: suspend CoroutineScope.() -> T): T = runBlocking(dispatcher, block)

    /** Waits, looking on the main thread every 20 ms, until `done` holds. */
    fun until(seconds: Double = 15.0, what: String = "it", done: () -> Boolean) {
        run {
            try {
                withTimeout((seconds * 1000).toLong()) { while (!done()) delay(20) }
            } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                throw AssertionError("Gave up waiting for $what after $seconds s")
            }
        }
    }

    override fun close() {
        scope.cancel()
        executor.shutdownNow()
    }
}

/** A server run in the test, over TLS, for the music server, podcast feeds and the like. */
class StandIn(private val handle: StandIn.(HttpExchange) -> Unit) : AutoCloseable {
    val requests = CopyOnWriteArrayList<String>()
    private val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        httpsConfigurator = HttpsConfigurator(TestTLS.server)
        createContext("/") { exchange ->
            requests += exchange.requestMethod + " " + exchange.requestURI.path + (exchange.requestURI.rawQuery?.let { "?$it" } ?: "")
            try {
                handle(exchange)
            } catch (_: IOException) {
            } catch (failure: Exception) {
                failure.printStackTrace()
                runCatching { exchange.sendResponseHeaders(500, -1) }
            } finally {
                exchange.close()
            }
        }
        executor = Executors.newCachedThreadPool()
        start()
    }
    val port: Int get() = server.address.port
    val base: String get() = "https://localhost:$port"

    fun reply(exchange: HttpExchange, status: Int, body: ByteArray = ByteArray(0), type: String? = null) {
        type?.let { exchange.responseHeaders.add("Content-Type", it) }
        exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
        if (body.isNotEmpty()) exchange.responseBody.use { it.write(body) }
    }

    override fun close() {
        server.stop(0)
    }
}

/** A picture as the tests decode one: no pixels, only its size, read from bytes [FakePicture.bytes] made. */
class FakeImage(override val width: Int, override val height: Int, val bytes: ByteArray) : ImageBitmap {
    override val colorSpace: ColorSpace get() = ColorSpaces.Srgb
    override val hasAlpha: Boolean get() = false
    override val config: ImageBitmapConfig get() = ImageBitmapConfig.Argb8888
    override fun prepareToDraw() {}
    override fun readPixels(buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int, bufferOffset: Int, stride: Int) {}
}

/** Pictures for the tests: JPEG's first bytes, which make them pictures to `EmbeddedArtwork`, then a label. */
object FakePicture {
    fun bytes(label: String, size: Int = 0): ByteArray {
        val head = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + label.toByteArray()
        return if (size > head.size) head + ByteArray(size - head.size) else head
    }

    fun label(bytes: ByteArray): String = String(bytes, 4, bytes.size - 4).trimEnd('\u0000')

    /** Decodes what [bytes] made, at 600 pixels, and nothing else. */
    fun install() {
        Lookup.decoder = { data, maxPixel ->
            if (data.size >= 4 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte()) FakeImage(maxPixel, maxPixel, data) else null
        }
    }
}

/** A keychain sealed with a key made for the test, in a fresh folder. */
fun testKeychain(directory: File = Files.createTempDirectory("1pod-keychain").toFile(), key: SecretKey = testKey()): Keychain =
    Keychain(directory) { key }

fun testKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

fun temporaryFolder(): File = Files.createTempDirectory("1pod-test").toFile()
