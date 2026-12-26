package app.onepod.core

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.StringReader
import java.util.Base64
import javax.xml.parsers.ParserConfigurationException
import javax.xml.parsers.SAXParserFactory
import kotlinx.serialization.Serializable
import org.xml.sax.Attributes
import org.xml.sax.EntityResolver
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

// Ported from Native/OnePodCore/Sources/OnePodCore/Nextcloud.swift.

/**
 * A Nextcloud account as the server's own sign-in hands it over: an app password, not the
 * listener's real one, which can be revoked from the server at any time.
 */
@Serializable
data class CloudAccount(
    val server: String,
    /** The name the listener signed in with. Every request is authorized with it. */
    val user: String,
    val appPassword: String,
    /**
     * The account's id on the server, which names its folder of files. It is not always the name
     * signed in with: an email address or a directory's name signs in to an account with an id of
     * its own. Null until the server has been asked, and then the name signed in with stands in.
     */
    val userID: String? = null,
) {
    /** The header that goes with every request to the server. */
    val authorization: String
        get() = "Basic " + Base64.getEncoder().encodeToString("$user:$appPassword".toByteArray(Charsets.UTF_8))

    /** The name in the address of the account's files. */
    val filesUser: String get() = userID ?: user
}

/** A folder or an audio file on the server. `path` is relative to the account's files, with no slash at either end. */
data class CloudItem(
    val path: String,
    val isFolder: Boolean,
    val byteLength: Long? = null,
    val modifiedAtMillis: Long = 0,
) {
    val id: String get() = path
    val name: String get() = WebAddress.lastPathComponent(path)
    val format: AudioFormat? get() = if (isFolder) null else AudioFormat.fromExtension(WebAddress.pathExtension(path))
}

/**
 * Reads a server address the way people type one. Plain HTTP is refused: the app password
 * goes out with every request and would be readable on the network.
 */
fun cloudServerURL(typed: String): String? {
    var text = typed.trim()
    if (text.isEmpty()) return null
    if (!SwiftText.contains(text, "://")) text = "https://$text"
    val parts = WebParts.of(text) ?: return null
    if (parts.scheme?.lowercase() != "https") return null
    val host = parts.host ?: return null
    if (host.isEmpty()) return null
    parts.user = null
    parts.password = null
    parts.query = null
    parts.fragment = null
    // Everything from here on is a page of the server, as in an address copied from the browser.
    val pages = setOf("index.php", "remote.php", "apps", "login")
    val folders = SwiftText.split(parts.path, "/").takeWhile { it.lowercase() !in pages }
    parts.path = folders.joinToString("") { "/$it" }
    return parts.url
}

/**
 * Joins a component to a server address as URL.appendingPathComponent does. A server that is not
 * a web address (Swift's URL type rules that out) has the encoded component joined as text.
 */
private fun appendingPathComponent(address: String, component: String): String =
    WebAddress.appendingPathComponent(address, component)
        ?: (address.trimEnd('/') + "/" + WebAddress.percentEncode(component, WebAddress.pathMask))

/** Where the browser sign-in starts. POST to it. */
fun cloudLoginStartURL(server: String): String = appendingPathComponent(server, "index.php/login/v2")

data class CloudLoginStart(
    /** The page the listener signs in on, in their browser. */
    val login: String,
    /** Where the app asks whether they have finished. */
    val poll: String,
    val token: String,
)

fun parseCloudLoginStart(data: ByteArray, server: String): CloudLoginStart? {
    val token: String
    val endpoint: String
    val loginText: String
    try {
        with(ReplyJSON) {
            val reply = parse(data).asObject()
            val poll = reply.requiredObject("poll")
            token = poll.requiredString("token")
            endpoint = poll.requiredString("endpoint")
            loginText = reply.requiredString("login")
        }
    } catch (e: ReplyJSON.Mismatch) {
        return null
    }
    val login = WebAddress.url(loginText) ?: return null
    val poll = WebAddress.url(endpoint) ?: return null
    if (!sameServer(login, server) || !sameServer(poll, server) || token.isEmpty()) return null
    return CloudLoginStart(login = login.text, poll = poll.text, token = token)
}

/**
 * The account, once the listener has finished signing in. The server names itself in the
 * reply. That address is used only when it is the same host that was asked.
 */
fun parseCloudLoginResult(data: ByteArray, server: String): CloudAccount? {
    val named: String
    val loginName: String
    val appPassword: String
    try {
        with(ReplyJSON) {
            val reply = parse(data).asObject()
            named = reply.requiredString("server")
            loginName = reply.requiredString("loginName")
            appPassword = reply.requiredString("appPassword")
        }
    } catch (e: ReplyJSON.Mismatch) {
        return null
    }
    if (loginName.isEmpty() || appPassword.isEmpty()) return null
    val home = cloudServerURL(named)?.takeIf { address -> WebAddress.url(address)?.let { sameServer(it, server) } == true } ?: server
    return CloudAccount(server = home, user = loginName, appPassword = appPassword)
}

/**
 * Where the server says which account is signed in. Asked once after signing in, with the header
 * `OCS-APIRequest: true`, which the server wants on every request to this interface.
 */
fun cloudUserURL(server: String): String = appendingPathComponent(server, "ocs/v1.php/cloud/user") + "?format=json"

/**
 * The account's id, from the server's answer about the signed-in account. Null when the answer is
 * not that, or names no id that can stand in an address: empty, "." or "..", or with a slash.
 */
fun parseCloudUserID(data: ByteArray): String? {
    val status: String?
    val id: String
    try {
        with(ReplyJSON) {
            val ocs = parse(data).asObject().requiredObject("ocs")
            status = ocs.optionalObject("meta")?.optionalString("status")
            id = ocs.requiredObject("data").requiredString("id")
        }
    } catch (e: ReplyJSON.Mismatch) {
        return null
    }
    if (status != null && status.lowercase() != "ok") return null
    if (id.isEmpty() || id == "." || id == ".." || id.contains('/')) return null
    return id
}

private fun sameServer(url: WebAddress, server: String): Boolean =
    url.scheme?.lowercase() == "https" && url.urlHost?.lowercase() == WebAddress.url(server)?.urlHost?.lowercase()

/**
 * True when `url` is HTTPS on the host `server` names. A request to the listener's Nextcloud or
 * music server follows a redirect only when this holds, so the password or token it carries
 * goes to that server and nowhere else.
 */
fun sameServer(url: String, server: String): Boolean = WebAddress.url(url)?.let { sameServer(it, server) } == true

/**
 * The WebDAV address of a folder or file in the account. The folder is named by the account's id,
 * and by the name signed in with until the id is known.
 */
fun cloudFilesURL(account: CloudAccount, path: String): String {
    var url = appendingPathComponent(appendingPathComponent(account.server, "remote.php/dav/files"), account.filesUser)
    for (part in SwiftText.split(path, "/")) {
        if (part != "." && part != "..") url = appendingPathComponent(url, part)
    }
    return url
}

private const val cloudListingText = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
    "<d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getcontentlength/><d:getlastmodified/></d:prop></d:propfind>"

/** What a listing asks the server for. A fresh copy each time. */
val cloudListingBody: ByteArray get() = cloudListingText.toByteArray(Charsets.UTF_8)

/**
 * Reads a WebDAV listing of `path`: the folders in it, then the audio files, each in name order.
 * The folder itself, other kinds of file, and anything the server names outside `path` are left out.
 * `account` is not read, as in the Swift.
 */
fun parseCloudListing(data: ByteArray, account: CloudAccount, path: String): List<CloudItem> =
    parseCloudFolder(data, account, path).items

/**
 * What one folder on the server holds: the folders and audio files a listener can open, and
 * apart from those the pictures, which only ever serve as an album's cover.
 */
data class CloudFolder(val items: List<CloudItem>, val pictures: List<CloudItem>)

fun parseCloudFolder(data: ByteArray, account: CloudAccount, path: String): CloudFolder {
    val reader = ListingReader()
    XMLReading.parse(data, reader)
    val root = "/remote.php/dav/files/"
    val folder = SwiftText.split(path, "/").joinToString("/")
    val items = mutableListOf<CloudItem>()
    val pictures = mutableListOf<CloudItem>()
    val seen = mutableSetOf<String>()
    for (entry in reader.entries) {
        val decoded = WebAddress.percentDecode(entry.href) ?: continue
        val start = decoded.indexOf(root)
        if (start < 0) continue
        var parts = SwiftText.split(decoded.substring(start + root.length), "/")
        if (parts.isEmpty()) continue
        parts = parts.drop(1)
        if (parts.contains("..") || parts.contains(".")) continue
        val itemPath = parts.joinToString("/")
        // Direct children only.
        val parent = parts.dropLast(1).joinToString("/")
        if (itemPath.isEmpty() || itemPath == folder || parent != folder || !seen.add(itemPath)) continue
        val item = CloudItem(path = itemPath, isFolder = entry.isFolder, byteLength = entry.length, modifiedAtMillis = entry.modified)
        if (item.isFolder || item.format != null) {
            items += item
        } else if (WebAddress.pathExtension(item.name).lowercase() in pictureEndings) {
            pictures += item
        }
    }
    val sorted = items.sortedWith { lhs, rhs ->
        if (lhs.isFolder != rhs.isFolder) (if (lhs.isFolder) -1 else 1) else Integer.signum(standardCompare(lhs.name, rhs.name))
    }
    return CloudFolder(items = sorted, pictures = pictures)
}

/**
 * Reads a listing as the Swift's XMLParser delegate does, with namespaces processed: elements are
 * known by their local name, whatever their prefix. The delegate has no CDATA callback, so
 * XMLParser hands a CDATA section over as plain text, as here.
 */
private class ListingReader : DefaultHandler() {
    class Entry {
        var href = ""
        var isFolder = false
        var length: Long? = null
        var modified = 0L
    }

    val entries = mutableListOf<Entry>()
    private var current: Entry? = null
    private val text = StringBuilder()

    override fun startElement(uri: String?, localName: String?, qName: String, attributes: Attributes) {
        val name = XMLReading.localName(qName)
        text.setLength(0)
        if (name == "response") current = Entry()
        if (name == "collection") current?.isFolder = true
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        text.appendRange(ch, start, start + length)
    }

    override fun endElement(uri: String?, localName: String?, qName: String) {
        val value = text.toString().trim()
        when (XMLReading.localName(qName)) {
            "href" -> current?.let { if (it.href.isEmpty()) it.href = value }
            "getcontentlength" -> current?.length = SwiftText.int64(value)
            "getlastmodified" -> current?.modified = WebDates.webDAV(value) ?: 0
            "response" -> {
                current?.let { if (it.href.isNotEmpty()) entries += it }
                current = null
            }
        }
        text.setLength(0)
    }
}

/**
 * XML read as Foundation's XMLParser reads it: element by element until the end or the first
 * error, and what was read before an error stands. Names are given as written (qualified names),
 * which is what XMLParser gives without namespace processing; a reader that processes namespaces
 * takes [localName]. Libxml2 under XMLParser reads an undeclared prefix without complaint where a
 * namespace-aware JAXP parser stops, so namespaces are never processed here. Nothing is fetched:
 * an external DTD or entity reads as empty.
 */
internal object XMLReading {
    fun localName(qualifiedName: String): String = qualifiedName.substringAfter(':')

    /** False when the parser met something it could not read, and stopped there. */
    fun parse(data: ByteArray, handler: DefaultHandler): Boolean {
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = false
        factory.isValidating = false
        for (feature in listOf(
            "http://xml.org/sax/features/external-general-entities",
            "http://xml.org/sax/features/external-parameter-entities",
            "http://apache.org/xml/features/nonvalidating/load-external-dtd",
        )) {
            try {
                factory.setFeature(feature, false)
            } catch (e: Exception) {
                // Not every parser knows every feature; the resolver below covers what is left.
            }
        }
        try {
            val reader = factory.newSAXParser().xmlReader
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.entityResolver = EntityResolver { _, _ -> InputSource(StringReader("")) }
            reader.parse(InputSource(ByteArrayInputStream(data)))
            return true
        } catch (e: SAXException) {
            // The document stops being read at its first error, as XMLParser stops.
        } catch (e: IOException) {
        } catch (e: ParserConfigurationException) {
        }
        return false
    }
}
