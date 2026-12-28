package app.onepod.core

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.text.Normalizer
import java.util.UUID

// Ported from Native/OnePodCore/Sources/OnePodCore/Files.swift.
//
// Not ported: `drained`, which gives each chunk of `streamCopy` an autorelease pool of its own.
// The JVM has no autorelease pools; `streamCopy` reuses one buffer instead, so one megabyte is
// alive at a time. `withScopedAccess`, which brackets work with a security-scoped grant, has no
// meaning on Android: a picked file arrives through the Storage Access Framework and the app
// copies it to a staging file before any of this sees it.

/** How the library puts a file in place: copied or taken under a partial name, then renamed. */
internal interface FileStaging {
    fun writePartial(from: File, name: String): Long

    /** Takes a file that was copied for this import already, instead of copying it again. */
    fun adoptPartial(from: File, name: String): Long {
        val count = writePartial(from, name)
        try { removeItem(from) } catch (_: Exception) {}
        return count
    }

    fun promotePartial(name: String, to: String)
    fun remove(relative: String)
    fun exists(relative: String): Boolean
    fun byteCount(relative: String): Long?
}

internal class POSIXFileStaging(val root: File) : FileStaging {
    override fun writePartial(from: File, name: String): Long {
        val destination = url(name)
        createDirectories(destination.parentFile)
        if (destination.exists()) removeItem(destination)
        val count = streamCopy(from, destination)
        synchronize(destination)
        return count
    }

    /** A rename when the copy is on the same volume, which it is for the app's own scratch folder. */
    override fun adoptPartial(from: File, name: String): Long {
        val destination = url(name)
        createDirectories(destination.parentFile)
        if (destination.exists()) removeItem(destination)
        moveItem(from, destination)
        return byteCount(name) ?: throw ImportFailure(ImportFailureReason.unreadable)
    }

    override fun promotePartial(name: String, to: String) {
        val source = url(name)
        val destination = url(to)
        createDirectories(destination.parentFile)
        if (destination.exists()) removeItem(destination)
        moveItem(source, destination)
    }

    override fun remove(relative: String) {
        val target = url(relative)
        if (target.exists()) removeItem(target)
    }

    override fun exists(relative: String): Boolean = url(relative).exists()

    override fun byteCount(relative: String): Long? = fileSize(url(relative))

    private fun url(relative: String): File = File(root, relative)
}

/**
 * Copies a file one megabyte at a time, so a large file never sits in memory whole. A copy that
 * fails takes away what it had written, which on a full phone is room the next song may need.
 */
internal fun streamCopy(from: File, to: File): Long {
    try {
        return copyBytes(from, to)
    } catch (error: Exception) {
        try { removeItem(to) } catch (_: Exception) {}
        throw error
    }
}

private fun copyBytes(from: File, to: File): Long {
    FileInputStream(from).use { input ->
        FileOutputStream(to).use { output ->
            val chunk = ByteArray(1024 * 1024)
            var total = 0L
            while (true) {
                val count = input.read(chunk)
                if (count <= 0) break
                output.write(chunk, 0, count)
                total += count
            }
            return total
        }
    }
}

/**
 * Where one import, album kept or folder added puts its copies: a folder of its own inside the
 * app's scratch folder, made when the first copy is written. Each removes only its own when it is
 * done. They used to share one, and a picker import ending removed the song an album being kept
 * had just downloaded. The whole scratch folder is emptied at launch, when nothing is at work.
 */
fun newScratchFolder(within: File): File = File(within, UUID.randomUUID().toString().uppercase())

/** A copy of a file in `into`, under a new name, flushed to the disk. */
fun stageCopy(of: File, into: File): File {
    createDirectories(into)
    val destination = File(into, UUID.randomUUID().toString().uppercase() + ".partial")
    streamCopy(of, destination)
    synchronize(destination)
    return destination
}

/**
 * The audio files under a folder, sorted by path. Hidden files and folders are passed over, and
 * so are links. (Apple's packages, which the iPhone also passes over, do not exist on Android.)
 */
fun audioFiles(directory: File): List<File> = regularFiles(directory) { AudioFormat.fromExtension(it) != null }

/** The M3U playlists in a folder and the folders inside it. */
fun playlistFiles(directory: File): List<File> = regularFiles(directory, ::isPlaylistFile)

/** Whether a file's ending is a playlist's. */
fun isPlaylistFile(ending: String): Boolean = swiftLowercased(ending) in setOf("m3u", "m3u8")

private fun regularFiles(directory: File, wanted: (String) -> Boolean): List<File> {
    val given = directory.toPath()
    if (!Files.isDirectory(given)) return emptyList()
    // A link to a folder is followed for the folder itself, never inside it.
    val start = if (Files.isSymbolicLink(given)) (try { given.toRealPath() } catch (_: IOException) { return emptyList() }) else given
    val files = mutableListOf<File>()
    Files.walkFileTree(start, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
            if (dir != start && isHidden(dir)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (isHidden(file) || attrs.isSymbolicLink || !attrs.isRegularFile) return FileVisitResult.CONTINUE
            if (wanted(NSPath.pathExtension(file.fileName.toString()))) files += given.resolve(start.relativize(file)).toFile()
            return FileVisitResult.CONTINUE
        }

        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
    })
    return files.sortedWith { a, b -> scalarOrder.compare(a.path, b.path) }
}

private fun isHidden(path: Path): Boolean = path.fileName?.toString()?.startsWith(".") == true

/** One audio file inside something the listener picked. */
data class PickedFile(
    val file: File,
    val relativePath: String,
    val modifiedAtMillis: Long,
    val byteLength: Long,
)

data class PickedSelection(val isFolder: Boolean, val files: List<PickedFile>)

/** What a picked file or folder holds, in the order it is imported. Null when nothing is there. */
fun pickedFiles(at: File): PickedSelection? {
    if (!at.exists()) return null
    val folder = at.isDirectory
    val files = (if (folder) audioFiles(at) else listOf(at)).map { file ->
        PickedFile(
            file = file,
            relativePath = if (folder) libraryRelativePath(at, file) else file.name,
            modifiedAtMillis = modifiedMillis(file),
            byteLength = fileSize(file) ?: 0,
        )
    }
    return PickedSelection(folder, files)
}

internal val pictureEndings = setOf("jpg", "jpeg", "jpe", "jfif", "png", "webp", "gif", "bmp", "tif", "tiff", "heic", "avif")

/** The folders inside an album folder that may hold its scans. */
val scanFolderNames: Set<String> = setOf("artwork", "art", "cover", "covers", "scans", "scan", "images", "album art", "folder art")

/**
 * The picture an album folder carries beside its songs: cover.jpg, folder.jpg and the many
 * ways those are spelled. A folder holding exactly one picture is taken to mean that one.
 */
fun folderCover(directory: File): File? {
    val names = directory.list()?.toList() ?: emptyList()
    return folderCoverName(names, directory.name)?.let { File(directory, it) }
}

/**
 * The same choice as `folderCover`, made from the names in a folder wherever it is: on the
 * phone, or on a server that lists them.
 */
fun folderCoverName(among: List<String>, folder: String): String? {
    val pictures = among.filter { name ->
        !name.startsWith(".") && NSPath.pathExtension(name).lowercase() in pictureEndings
    }.sortedWith(scalarOrder)
    fun stem(name: String): String = NSPath.deletingPathExtension(name).lowercase()
    for (wanted in listOf("cover", "folder", "front", "album", "albumart", "artwork")) {
        pictures.firstOrNull { stem(it) == wanted }?.let { return it }
    }
    val album = nameWords(folder)
    val others = setOf("back", "rear", "inside", "inlay", "inner", "booklet", "disc", "disk", "cd", "label", "spine", "tray", "matrix", "small", "thumb")
    val clean = pictures.filter { name -> nameWords(stem(name)).none { it in others } }
    // "Artist - Album (Front)", "cover_large", "AlbumArt_{...}_Large", or the album's own name.
    for (part in listOf("front", "cover", "folder", "albumart", "album art", "artwork")) {
        clean.firstOrNull { stem(it).contains(part) }?.let { return it }
    }
    if (album.isNotEmpty()) {
        clean.firstOrNull { nameWords(stem(it)) == album }?.let { return it }
    }
    return if (pictures.size == 1) pictures[0] else null
}

/**
 * The folders to look in for a song's cover, nearest first: its own, and for one disc of an
 * album the album's folder above it, never above `within`. Paths are the server's, split by "/".
 */
fun coverFolders(forFile: String, within: String): List<String> {
    val parts = forFile.split('/').filter { it.isNotEmpty() }.toMutableList()
    val top = within.split('/').filter { it.isNotEmpty() }
    if (parts.isEmpty()) return emptyList()
    parts.removeAt(parts.lastIndex)
    val folders = mutableListOf<String>()
    while (true) {
        folders += parts.joinToString("/")
        val name = parts.lastOrNull()
        if (name == null || !isDiscFolder(name) || parts.size <= top.size || parts.subList(0, top.size) != top) break
        parts.removeAt(parts.lastIndex)
    }
    return folders
}

private val discFolder = Regex("^(cd|disc|disk|dvd|lp|vinyl|side)[ ._-]*([0-9]{1,2}|[a-h])$", RegexOption.IGNORE_CASE)

/** True for a folder that is one disc of an album: "CD1", "Disc 2", "Disk 01", "Side A". */
internal fun isDiscFolder(name: String): Boolean = discFolder.containsMatchIn(name)

/**
 * The cover lying nearest a song, inside the folder that was picked: beside the song, in a
 * folder of scans there, or, for one disc of an album, beside and in the album's folder.
 */
fun folderArtwork(file: File, within: File): EmbeddedArtwork? {
    var directory = (file.absoluteFile.parentFile ?: return null).normalize()
    val top = within.absoluteFile.normalize().path
    while (true) {
        folderArtwork(directory)?.let { return it }
        if (!isDiscFolder(directory.name) || directory.path == top || !directory.path.startsWith("$top/")) return null
        directory = directory.parentFile ?: return null
    }
}

/**
 * The cover an album folder carries, as a picture, from the folder itself or a folder of scans
 * in it. Null when there is none, or when a file with a cover's name is not a picture.
 */
fun folderArtwork(directory: File): EmbeddedArtwork? {
    fun read(file: File?): EmbeddedArtwork? {
        if (file == null) return null
        val size = fileSize(file) ?: return null
        if (size <= 0 || size >= EmbeddedArtwork.maxBytes) return null
        val bytes = try { file.readBytes() } catch (_: Exception) { return null }
        if (EmbeddedArtwork.kind(bytes) == null) return null
        return EmbeddedArtwork.of("", bytes)
    }
    read(folderCover(directory))?.let { return it }
    val names = (directory.list()?.toList() ?: emptyList()).sortedWith(scalarOrder)
    for (name in names) {
        if (name.lowercase() !in scanFolderNames) continue
        read(folderCover(File(directory, name)))?.let { return it }
    }
    return null
}

/**
 * Where a file sits inside a picked folder, starting with the folder's own name: "Music/Album/01.flac".
 * A file outside the folder is placed straight inside it.
 */
fun libraryRelativePath(root: File, file: File): String {
    val rootParts = components(resolvedPath(root))
    val fileParts = components(resolvedPath(file))
    val suffix = if (fileParts.size >= rootParts.size && fileParts.subList(0, rootParts.size) == rootParts) {
        fileParts.drop(rootParts.size)
    } else {
        listOf(file.name)
    }
    return (listOf(root.name) + suffix).joinToString("/")
}

private fun components(path: Path): List<String> = listOfNotNull(path.root?.toString()) + path.map { it.toString() }

/** The path with "." and ".." taken out and its links resolved, as far as it exists. */
private fun resolvedPath(file: File): Path {
    val path = file.toPath().toAbsolutePath().normalize()
    try {
        return path.toRealPath()
    } catch (_: IOException) {
        var existing = path
        val rest = ArrayDeque<String>()
        while (!Files.exists(existing)) {
            rest.addFirst(existing.fileName?.toString() ?: break)
            existing = existing.parent ?: break
        }
        val base = try { existing.toRealPath() } catch (_: IOException) { existing }
        return rest.fold(base) { acc, part -> acc.resolve(part) }
    }
}

/** Why an import failed, from what was thrown. A full disk is told apart; anything else is unreadable. */
fun importFailure(error: Throwable): ImportFailureReason {
    if (error is ImportFailure) return error.reason
    if (isNoSpace(error)) return ImportFailureReason.noSpace
    return ImportFailureReason.unreadable
}

fun stagingFailure(filename: String, error: Throwable): ImportItemResult =
    ImportItemResult.Failed(filename, importFailure(error))

/** Staging whose writes fail as a full disk does, for checking what an import does then. */
internal data class ThrowingStaging(val base: POSIXFileStaging, val failWrites: Boolean) : FileStaging {
    override fun writePartial(from: File, name: String): Long {
        if (failWrites) throw noSpace()
        return base.writePartial(from, name)
    }

    override fun promotePartial(name: String, to: String) = base.promotePartial(name, to)
    override fun remove(relative: String) = base.remove(relative)
    override fun exists(relative: String): Boolean = base.exists(relative)
    override fun byteCount(relative: String): Long? = base.byteCount(relative)
}

// MARK: What FileManager and NSString do, for the files above and the library.

/**
 * The error a full disk gives: ENOSPC. The JVM reports it as an IOException with the system's
 * text, and Android's ErrnoException names the code, so both are recognised by their message.
 */
internal fun isNoSpace(error: Throwable): Boolean {
    var cause: Throwable? = error
    var depth = 0
    while (cause != null && depth < 8) {
        if (cause !is ImportFailure) {
            val message = cause.message ?: ""
            if ("ENOSPC" in message || "No space left on device" in message) return true
        }
        cause = cause.cause
        depth += 1
    }
    return false
}

/** The error a full disk gives, for staging that pretends to be full. */
internal fun noSpace(): IOException = IOException("ENOSPC (No space left on device)")

/** The file's length, or null when there is no file there. Links are followed. */
internal fun fileSize(file: File): Long? = try {
    val attributes = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
    if (attributes.isDirectory) null else attributes.size()
} catch (_: Exception) {
    null
}

/** When the file last changed, in milliseconds, or 0 when that cannot be read. */
internal fun modifiedMillis(file: File): Long = try {
    Files.getLastModifiedTime(file.toPath()).toMillis()
} catch (_: Exception) {
    0
}

/** Creates a folder and the folders above it. Throws when a file is in the way. */
internal fun createDirectories(directory: File?) {
    if (directory != null) Files.createDirectories(directory.toPath())
}

/** Deletes a file, or a folder with everything in it. Throws when that fails, as FileManager does. */
internal fun removeItem(file: File) {
    val path = file.toPath()
    if (Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        Files.walk(path).use { walk -> walk.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
    } else {
        Files.delete(path)
    }
}

/**
 * Renames a file, in one step where it stays on the same volume. Across volumes it is copied and
 * the original removed, as FileManager's move does.
 */
internal fun moveItem(from: File, to: File) {
    try {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(from.toPath(), to.toPath())
    }
}

/** Writes the bytes to a file beside the target and renames it into place, as Data's `.atomic` write does. */
internal fun writeAtomically(file: File, bytes: ByteArray) {
    val directory = file.absoluteFile.parentFile
    val temporary = File.createTempFile(".${file.name}.", ".tmp", directory)
    try {
        FileOutputStream(temporary).use { it.write(bytes) }
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (error: Exception) {
        temporary.delete()
        throw error
    }
}

/** Flushes a file's bytes to the disk, as FileHandle's `synchronize` does. */
private fun synchronize(file: File) {
    FileChannel.open(file.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
}

/**
 * Swift's `<` on strings: by Unicode scalar values, with strings that are the same text in
 * another normal form counted as the same.
 */
internal val scalarOrder: Comparator<String> = Comparator { a, b ->
    val x = Normalizer.normalize(a, Normalizer.Form.NFC)
    val y = Normalizer.normalize(b, Normalizer.Form.NFC)
    var i = 0
    var j = 0
    while (i < x.length && j < y.length) {
        val p = x.codePointAt(i)
        val q = y.codePointAt(j)
        if (p != q) return@Comparator p.compareTo(q)
        i += Character.charCount(p)
        j += Character.charCount(q)
    }
    (x.length - i).compareTo(y.length - j)
}

/**
 * What NSString's path methods answer. Runs of slashes count as one and a slash at the end is
 * dropped. An extension is what follows the last dot of the last component, unless it is empty,
 * holds a space, or nothing but dots comes before it.
 */
internal object NSPath {
    private fun standardized(path: String): String {
        if (path.isEmpty()) return ""
        val joined = path.split('/').filter { it.isNotEmpty() }.joinToString("/")
        return if (path.startsWith("/")) "/$joined" else joined
    }

    fun lastPathComponent(path: String): String {
        val clean = standardized(path)
        return if (clean == "/") "/" else clean.substringAfterLast('/')
    }

    fun deletingLastPathComponent(path: String): String {
        val clean = standardized(path)
        if (clean == "/") return "/"
        val slash = clean.lastIndexOf('/')
        return when {
            slash < 0 -> ""
            slash == 0 -> "/"
            else -> clean.substring(0, slash)
        }
    }

    fun pathExtension(path: String): String {
        val name = lastPathComponent(path)
        val dot = name.lastIndexOf('.')
        if (dot < 0) return ""
        val ending = name.substring(dot + 1)
        val stem = name.substring(0, dot)
        if (ending.isEmpty() || ending.contains(' ') || stem.all { it == '.' }) return ""
        return ending
    }

    fun deletingPathExtension(path: String): String {
        val clean = standardized(path)
        val ending = pathExtension(clean)
        return if (ending.isEmpty()) clean else clean.substring(0, clean.length - ending.length - 1)
    }
}

/**
 * A name's words: lowercased, accents and widths folded, split on anything that is not a letter
 * or a digit. The same as `SongIndex.words` in Smart.swift, which Smart.kt ports; this file
 * keeps its own copy so it does not depend on that port.
 */
private fun nameWords(text: String): List<String> {
    val narrow = StringBuilder()
    for (character in text) {
        // Fullwidth and halfwidth forms, and the ideographic space, as their plain counterparts.
        if (character == '\u3000' || character in '\uFF01'..'\uFFEE') {
            narrow.append(Normalizer.normalize(character.toString(), Normalizer.Form.NFKC))
        } else {
            narrow.append(character)
        }
    }
    val folded = folded(narrow.toString())
    val words = mutableListOf<String>()
    val word = StringBuilder()
    var index = 0
    while (index < folded.length) {
        val point = folded.codePointAt(index)
        val kind = Character.getType(point)
        val letterOrNumber = Character.isLetter(point) || kind == Character.DECIMAL_DIGIT_NUMBER.toInt() ||
            kind == Character.LETTER_NUMBER.toInt() || kind == Character.OTHER_NUMBER.toInt()
        // A mark belongs to the character before it, as it does in a Swift Character.
        val mark = kind == Character.NON_SPACING_MARK.toInt() || kind == Character.COMBINING_SPACING_MARK.toInt() ||
            kind == Character.ENCLOSING_MARK.toInt()
        if (letterOrNumber || (mark && word.isNotEmpty())) {
            word.appendCodePoint(point)
        } else if (word.isNotEmpty()) {
            words += word.toString()
            word.setLength(0)
        }
        index += Character.charCount(point)
    }
    if (word.isNotEmpty()) words += word.toString()
    return words
}
