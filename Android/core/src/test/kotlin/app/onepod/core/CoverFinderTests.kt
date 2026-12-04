package app.onepod.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Files
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Ported from Native/OnePodCore/Tests/OnePodCoreTests/CoverFinderTests.swift.

/**
 * The tag reader on every kind of file the player takes, and the ways a cover is found when a
 * song has none of its own.
 */
class CoverFinderTests {
    // The iPhone always has ImageIO to shrink covers with. Here the tests install javax.imageio.
    @BeforeTest fun installPictures() = installImageIOPictures()

    @AfterTest fun removePictures() { Pictures.installed = null }

    private fun b32(value: Int): ByteArray = bytesOf(value shr 24 and 255, value shr 16 and 255, value shr 8 and 255, value and 255)
    private fun l32(value: Int): ByteArray = bytesOf(value and 255, value shr 8 and 255, value shr 16 and 255, value shr 24 and 255)
    private fun sync(value: Int): ByteArray = bytesOf(value shr 21 and 127, value shr 14 and 127, value shr 7 and 127, value and 127)
    private fun latin(text: String): ByteArray = text.toByteArray(Charsets.ISO_8859_1)

    /** Reads the bytes the two ways the app can, and expects the same answer. */
    private fun read(data: ByteArray, name: String = "file.bin"): AudioTags {
        val root = Fixture.makeRoot()
        try {
            val url = File(root, name)
            url.writeBytes(data)
            val tags = readTags(file = url)
            if (data.size < 3_000_000) assertEquals(readTags(prefix = data), tags)
            return tags
        } finally {
            root.deleteRecursively()
        }
    }

    // MARK: M4A

    private fun box(type: String, body: ByteArray): ByteArray = b32(body.size + 8) + latin(type) + body
    private fun value(kind: Int, body: ByteArray): ByteArray = box("data", b32(kind) + b32(0) + body)

    private fun m4a(covers: List<ByteArray> = emptyList(), moovFirst: Boolean = false, longAudio: Boolean = false, plainMeta: Boolean = false, audio: Int = 4096): ByteArray {
        var list = box("©nam", value(1, "Fallin'".toByteArray())) + box("©ART", value(1, "Alicia Keys".toByteArray()))
        list += box("©alb", value(1, "Songs In A Minor".toByteArray())) + box("aART", value(1, "Alicia Keys & Co".toByteArray()))
        list += box("trkn", value(0, bytesOf(0, 0, 0, 4, 0, 16, 0, 0))) + box("disk", value(0, bytesOf(0, 0, 0, 2, 0, 2)))
        if (covers.isNotEmpty()) list += box("covr", covers.fold(ByteArray(0)) { all, cover -> all + value(13, cover) })
        val handler = box("hdlr", ByteArray(25))
        val meta = box("meta", (if (plainMeta) ByteArray(0) else b32(0)) + handler + box("ilst", list))
        val moov = box("moov", box("mvhd", ByteArray(100)) + box("trak", ByteArray(300)) + box("udta", meta))
        val start = box("ftyp", latin("M4A ") + b32(0) + latin("M4A mp42"))
        val mdat = if (longAudio) b32(1) + latin("mdat") + b32(0) + b32(audio + 16) + ByteArray(audio) { 0x55 } else box("mdat", ByteArray(audio) { 0x55 })
        return start + (if (moovFirst) moov + mdat else mdat + moov)
    }

    @Test fun testM4ANamesAndCoverAreReadWhereverTheyAreInTheFile() {
        val cover = jpeg(side = 64)
        val back = jpeg(side = 48)
        for (data in listOf(m4a(covers = listOf(cover, back)), m4a(covers = listOf(cover), moovFirst = true), m4a(covers = listOf(cover), longAudio = true), m4a(covers = listOf(cover), plainMeta = true))) {
            val tags = read(data, "song.m4a")
            assertEquals("Fallin'", tags.title)
            assertEquals("Alicia Keys", tags.artist)
            assertEquals("Songs In A Minor", tags.album)
            assertEquals("Alicia Keys & Co", tags.albumArtist)
            assertEquals(4, tags.trackNumber)
            assertEquals(2, tags.disc)
            assertContentEquals(cover, tags.artwork?.bytes)
        }
        assertNull(read(m4a()).artwork)
        // Audio of any length in front costs nothing: thirty megabytes of it, with the names after.
        assertContentEquals(cover, read(m4a(covers = listOf(cover), audio = 30 * 1024 * 1024), "long.m4a").artwork?.bytes)
        // Cut anywhere, it gives what it has and stops.
        val whole = m4a(covers = listOf(cover))
        for (cut in 0 until whole.size step 97) readTags(prefix = whole.prefix(cut))
        // Sizes that lie are not followed.
        readTags(prefix = box("ftyp", latin("M4A ")) + b32(0x7FFF_FFFF) + latin("moov") + ByteArray(40))
        readTags(prefix = box("ftyp", latin("M4A ")) + b32(1) + latin("moov") + ByteArray(8) { 0xFF.toByte() } + ByteArray(40))
        readTags(prefix = box("ftyp", latin("M4A ")) + b32(3) + latin("moov") + ByteArray(40))
    }

    // MARK: MP3

    private fun frame(id: String, body: ByteArray, flags: Int = 0, size: ByteArray? = null): ByteArray =
        id.toByteArray() + (size ?: b32(body.size)) + bytesOf(0, flags) + body

    private fun text(id: String, value: String, v4: Boolean = false): ByteArray {
        val body = bytesOf(3) + value.toByteArray()
        return frame(id, body, size = if (v4) sync(body.size) else b32(body.size))
    }

    private fun tag(version: Int, frames: ByteArray, flags: Int = 0): ByteArray =
        "ID3".toByteArray() + bytesOf(version, 0, flags) + sync(frames.size) + frames

    private fun treated(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for ((index, byte) in data.withIndex()) {
            out.write(byte.toInt())
            val next = if (index + 1 < data.size) data[index + 1].toInt() and 0xFF else 0
            if ((byte.toInt() and 0xFF) == 0xFF && (next >= 0xE0 || next == 0)) out.write(0)
        }
        return out.toByteArray()
    }

    private val audio = bytesOf(0xFF, 0xFB, 0x90, 0x00) + ByteArray(400) { 0x55 }

    @Test fun testMP3TagsOfEveryShapeAreRead() {
        val cover = jpeg(side = 64)
        assertTrue(cover.prefix(4).contentEquals(bytesOf(0xFF, 0xD8, 0xFF, 0xE0)), "the picture has to hold the bytes that are treated")
        val picture = bytesOf(0) + "image/jpg".toByteArray() + bytesOf(0, 3, 0) + cover
        val names = text("TIT2", "Shout") + text("TPE1", "Tears for Fears")

        // 2.3 with the whole tag treated.
        var tags = read(tag(3, treated(names + frame("APIC", picture)), flags = 0x80) + audio)
        assertEquals("Shout", tags.title)
        assertContentEquals(cover, tags.artwork?.bytes)
        // The flag set by a program that did not do it.
        tags = read(tag(3, names + frame("APIC", picture), flags = 0x80) + audio)
        assertContentEquals(cover, tags.artwork?.bytes)
        // 2.4: each frame treated, with a length in front of it.
        val body = b32(picture.size) + treated(picture)
        tags = read(tag(4, text("TIT2", "Shout", v4 = true) + frame("APIC", body, flags = 0x03, size = sync(body.size)), flags = 0x80) + audio)
        assertEquals("Shout", tags.title)
        assertContentEquals(cover, tags.artwork?.bytes)
        // An extended header in front, in both layouts.
        assertEquals("Tears for Fears", read(tag(3, b32(6) + ByteArray(6) + names, flags = 0x40) + audio).artist)
        assertEquals("Shout", read(tag(4, sync(6) + bytesOf(1, 0) + text("TIT2", "Shout", v4 = true), flags = 0x40) + audio).title)
        // 2.4 with 2.3's sizes, as iTunes wrote them, where the two differ.
        val long = bytesOf(0) + "image/jpeg".toByteArray() + bytesOf(0, 3, 0) + cover
        assertTrue(long.size > 127)
        tags = read(tag(4, frame("APIC", long, size = b32(long.size)) + text("TIT2", "Shout", v4 = true)) + audio)
        assertContentEquals(cover, tags.artwork?.bytes)
        assertEquals("Shout", tags.title)
        // An empty frame, and padding.
        tags = read(tag(3, frame("TCON", ByteArray(0)) + names + ByteArray(500)) + audio)
        assertEquals("Shout", tags.title)
        // A description in UTF-16 ended with one zero instead of two.
        val odd = bytesOf(1) + "image/jpeg".toByteArray() + bytesOf(0, 3, 0) + cover
        assertContentEquals(cover, read(tag(3, frame("APIC", odd)) + audio).artwork?.bytes)
        // Two artists in one frame, and UTF-8 that says it is Latin-1.
        val two = frame("TPE1", bytesOf(3) + "Alicia Keys\u0000Jay-Z".toByteArray()) + frame("TALB", bytesOf(0) + "Déjà".toByteArray())
        tags = read(tag(3, two) + audio)
        assertEquals("Alicia Keys; Jay-Z", tags.artist)
        assertEquals("Déjà", tags.album)
        // UTF-16 with no mark.
        assertEquals("Woman", read(tag(3, frame("TIT2", bytesOf(1) + "Woman".toByteArray(Charsets.UTF_16LE))) + audio).title)
    }

    @Test fun testTagsAtTheEndOfAFileAreRead() {
        fun fixed(text: String, size: Int): ByteArray = latin(text) + ByteArray(size - latin(text).size)
        val v1 = "TAG".toByteArray() + fixed("Mad World", 30) + fixed("Tears for Fears", 30) + fixed("The Hurting", 30) + fixed("1983", 4) + fixed("", 28) + bytesOf(0, 2, 17)
        assertEquals(128, v1.size)
        var tags = read(audio + v1, "old.mp3")
        assertEquals("Mad World", tags.title)
        assertEquals("Tears for Fears", tags.artist)
        assertEquals("The Hurting", tags.album)
        assertEquals(2, tags.trackNumber)

        val cover = jpeg(side = 40)
        fun item(key: String, value: ByteArray, binary: Boolean = false): ByteArray =
            l32(value.size) + l32(if (binary) 2 else 0) + key.toByteArray() + bytesOf(0) + value
        val items = item("Title", "Change".toByteArray()) + item("Album Artist", "TFF".toByteArray()) + item("Cover Art (Front)", "front.jpg\u0000".toByteArray() + cover, binary = true)
        val footer = "APETAGEX".toByteArray() + l32(2000) + l32(items.size + 32) + l32(3) + l32(0) + ByteArray(8)
        // Both at once: the fuller one first, the old one for what is missing.
        tags = read(audio + items + footer + v1, "both.mp3")
        assertEquals("Change", tags.title)
        assertEquals("TFF", tags.albumArtist)
        assertEquals("Tears for Fears", tags.artist)
        assertContentEquals(cover, tags.artwork?.bytes)
        // A footer that lies about its length is not followed.
        readTags(prefix = audio + "APETAGEX".toByteArray() + l32(2000) + l32(0x7FFF_FFFF) + l32(3) + ByteArray(12))
    }

    // MARK: WAV, AIFF, Ogg

    @Test fun testWAVAndAIFFNamesAndCoversAreRead() {
        val cover = jpeg(side = 40)
        val id3 = tag(3, text("TIT2", "Troubles") + text("TPE1", "Alicia Keys") + frame("APIC", bytesOf(0) + "image/jpeg".toByteArray() + bytesOf(0, 3, 0) + cover))
        fun chunk(id: String, body: ByteArray, size: (Int) -> ByteArray): ByteArray = id.toByteArray() + size(body.size) + body + ByteArray(body.size % 2)
        fun info(id: String, text: String): ByteArray = chunk(id, text.toByteArray() + bytesOf(0), this::l32)
        val list = "INFO".toByteArray() + info("INAM", "From The List") + info("IART", "Listed") + info("IPRD", "List Album") + info("ITRK", "7")
        fun wav(chunks: ByteArray): ByteArray = "RIFF".toByteArray() + l32(chunks.size + 4) + "WAVE".toByteArray() + chunks
        val sound = chunk("fmt ", ByteArray(16), this::l32) + chunk("data", ByteArray(999), this::l32)
        var tags = read(wav(sound + chunk("LIST", list, this::l32)), "a.wav")
        assertEquals(listOf("From The List", "Listed", "List Album"), listOf(tags.title, tags.artist, tags.album))
        assertEquals(7, tags.trackNumber)
        tags = read(wav(chunk("LIST", list, this::l32) + sound + chunk("id3 ", id3, this::l32)), "b.wav")
        assertEquals("Troubles", tags.title, "the fuller tag wins")
        assertEquals("List Album", tags.album)
        assertContentEquals(cover, tags.artwork?.bytes)

        val aiff = chunk("COMM", ByteArray(18), this::b32) + chunk("NAME", "Named".toByteArray(), this::b32) + chunk("SSND", ByteArray(301), this::b32)
        fun form(chunks: ByteArray): ByteArray = "FORM".toByteArray() + b32(chunks.size + 4) + "AIFF".toByteArray() + chunks
        assertEquals("Named", read(form(aiff), "a.aiff").title)
        tags = read(form(aiff + chunk("ID3 ", id3, this::b32)), "b.aiff")
        assertEquals("Troubles", tags.title)
        assertContentEquals(cover, tags.artwork?.bytes)
        // A length that runs off the end, or is nothing like one.
        readTags(prefix = wav("LIST".toByteArray() + l32(0x7FFF_FFFF) + list))
        readTags(prefix = form("ID3 ".toByteArray() + ByteArray(4) { 0xFF.toByte() } + id3))
    }

    @Test fun testOggCommentsAndACoverAcrossManyPagesAreRead() {
        val cover = jpeg(side = 900)
        assertTrue(cover.size > 70_000, "more than one page holds")
        val block = b32(3) + b32(10) + "image/jpeg".toByteArray() + b32(0) + ByteArray(16) + b32(cover.size) + cover
        val rows = listOf("TITLE=Superwoman", "ARTIST=Alicia Keys", "ARTIST=Guest", "ALBUM=As I Am", "TRACKNUMBER=3/14", "metadata_block_picture=" + Base64.getEncoder().encodeToString(block))
        var comment = l32(4) + "test".toByteArray() + l32(rows.size)
        for (row in rows) comment += l32(row.toByteArray().size) + row.toByteArray()
        fun pages(packets: List<ByteArray>, serial: Int = 9): ByteArray {
            val out = ByteArrayOutputStream()
            for ((number, packet) in packets.withIndex()) {
                // Where the rest of the packet starts, in place of a shrinking copy of it.
                var rest = 0
                var done = false
                while (!done) {
                    val table = mutableListOf<Int>()
                    val body = ByteArrayOutputStream()
                    while (table.size < 255) {
                        val piece = minOf(255, packet.size - rest)
                        table += piece
                        body.write(packet, rest, piece)
                        rest += piece
                        if (piece < 255) { done = true; break }
                    }
                    val head = ByteArrayOutputStream()
                    head.write("OggS".toByteArray())
                    head.write(bytesOf(0, if (number == 0) 2 else 0))
                    head.write(ByteArray(8))
                    head.write(l32(serial))
                    head.write(ByteArray(8))
                    head.write(table.size)
                    head.write(bytesOf(*table.toIntArray()))
                    out.write(head.toByteArray())
                    out.write(body.toByteArray())
                }
            }
            return out.toByteArray()
        }
        for (data in listOf(
            pages(listOf("OpusHead".toByteArray() + ByteArray(11), "OpusTags".toByteArray() + comment, ByteArray(80))),
            pages(listOf(bytesOf(1) + "vorbis".toByteArray() + ByteArray(23), bytesOf(3) + "vorbis".toByteArray() + comment, ByteArray(80))),
        )) {
            val tags = read(data, "a.ogg")
            assertEquals("Superwoman", tags.title)
            assertEquals("Alicia Keys; Guest", tags.artist)
            assertEquals("As I Am", tags.album)
            assertEquals(3, tags.trackNumber)
            assertContentEquals(cover, tags.artwork?.bytes)
            for (cut in 0 until data.size step 4001) readTags(prefix = data.prefix(cut))
        }
    }

    @Test fun testAFLACFileWithAnID3TagOnItsFrontIsStillFLAC() {
        val cover = jpeg(side = 40)
        val disc = tag(3, text("TIT2", "From The ID3") + text("TPE2", "Only Here")) + flac(title = "From The FLAC", pictures = listOf(Triple(3, "image/jpeg", cover)))
        val tags = read(disc, "a.flac")
        assertEquals("From The FLAC", tags.title)
        assertEquals("Only Here", tags.albumArtist)
        assertContentEquals(cover, tags.artwork?.bytes)
        assertEquals(AudioFormat.flac, sniffFormat(header = disc.prefix(16), filename = "a.flac"))
        assertEquals(AudioFormat.mp3, sniffFormat(header = disc.prefix(16), filename = "a.mp3"))
    }

    @Test fun testNoBytesMakeTheReaderFall() {
        var seed = 42L
        fun next(): Byte {
            seed = seed * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
            return (seed ushr 33).toByte()
        }
        val starts = listOf(
            "ID3".toByteArray() + bytesOf(3, 0, 0x80), "ID3".toByteArray() + bytesOf(4, 0, 0xC0), "ID3".toByteArray() + bytesOf(2, 0, 0), "fLaC".toByteArray(),
            b32(24) + latin("ftypM4A "), "RIFF".toByteArray() + l32(100) + "WAVE".toByteArray(), "FORM".toByteArray() + b32(100) + "AIFF".toByteArray(), "OggS".toByteArray(), ByteArray(0),
        )
        for (start in starts) {
            for (length in listOf(0, 1, 5, 12, 40, 200, 1500)) {
                repeat(40) { readTags(prefix = start + ByteArray(length) { next() }) }
            }
        }
    }

    // MARK: Pictures of other kinds

    @Test fun testPicturesOfOtherKindsAreKeptAsJPEG() {
        assertEquals("image/tiff", EmbeddedArtwork.kind(bytesOf(0x49, 0x49, 0x2A, 0x00, 1, 1)))
        assertEquals("image/heic", EmbeddedArtwork.kind(bytesOf(0, 0, 0, 24) + "ftypheic".toByteArray()))
        assertEquals("image/avif", EmbeddedArtwork.kind(bytesOf(0, 0, 0, 24) + "ftypavif".toByteArray()))
        assertNull(EmbeddedArtwork.kind(bytesOf(0, 0, 0, 24) + "ftypM4A ".toByteArray()))
        assertNull(EmbeddedArtwork.kind("BMnot a bitmap".toByteArray()))
        // A two by two bitmap.
        var bitmap = "BM".toByteArray()
        for (number in listOf(70, 0, 54, 40, 2, 2)) bitmap += l32(number)
        bitmap += bytesOf(1, 0, 24, 0)
        bitmap += ByteArray(24)
        bitmap += ByteArray(16) { 0x7F }
        val art = assertNotNull(EmbeddedArtwork.of(mime = "", bytes = bitmap))
        assertEquals("image/bmp", art.mime)
        assertEquals("image/jpeg", shrunkCover(art).mime)
    }

    // MARK: A second reading

    @Test fun testSongsImportedByAnOlderReaderGetTheirNamesAndCovers() {
        val root = Fixture.makeRoot()
        try {
            val cover = jpeg(side = 90)
            val song = File(root, "04.m4a")
            song.writeBytes(m4a(covers = listOf(cover)))
            val library = File(root, "library")
            val store = LibraryStore(library)
            // As it was: nothing read from the file.
            val ids = store.import(listOf(
                ImportSource(relativePath = "Keys/04.m4a", modifiedAtMillis = 1, file = song, tags = AudioTags()),
                ImportSource(relativePath = "Keys/mine.m4a", modifiedAtMillis = 2, file = song, tags = AudioTags(title = "My Own Name", artist = "Me")),
            )).added
            assertEquals(listOf("04", "My Own Name"), store.ownedTracks().map { it.title })
            assertEquals(false, store.hasArtwork(ids[0]))
            store.close()
            val index = SQL(File(library, "index.sqlite").path)
            index.run("UPDATE meta SET value = '2' WHERE key = 'art_reader'")
            index.close()

            val reopened = LibraryStore(library)
            assertNull(reopened.hasArtwork(ids[0]))
            assertEquals(ids.toSet(), reopened.artworkBacklog().map { it.id }.toSet())
            var changed = 0
            for (item in reopened.artworkBacklog()) if (reopened.settle(readTags(file = item.file), item.id)) changed += 1
            assertEquals(2, changed)
            val tracks = reopened.ownedTracks()
            assertEquals("Fallin'", tracks[0].title)
            assertEquals("Alicia Keys", tracks[0].artist)
            assertEquals("Songs In A Minor", tracks[0].album)
            assertEquals(4, tracks[0].trackNumber)
            assertEquals(2, tracks[0].disc)
            // A name the tags gave before is left alone.
            assertEquals("My Own Name", tracks[1].title)
            assertEquals("Me", tracks[1].artist)
            assertEquals("Songs In A Minor", tracks[1].album)
            assertContentEquals(cover, reopened.artwork(ids[0])?.bytes)
            assertEquals(true, reopened.hasArtwork(ids[0]))
            assertTrue(reopened.artworkBacklog().isEmpty())
            assertFalse(reopened.settle(readTags(file = song), ids[0]), "nothing left to change")
            assertFalse(reopened.settle(AudioTags(title = "x"), assertNotNull(TrackID.of("stranger"))))
        } finally {
            root.deleteRecursively()
        }
    }

    // MARK: Cover files

    @Test fun testACoverFileIsFoundUnderTheNamesPeopleUse() {
        val root = Fixture.makeRoot()
        try {
            val picture = jpeg(side = 24)
            fun album(name: String, files: List<String>): File {
                val folder = File(root, name)
                for (file in files) {
                    val url = File(folder, file)
                    Files.createDirectories(url.parentFile.toPath())
                    url.writeBytes(picture)
                }
                return folder
            }
            fun found(name: String, files: List<String>): String? = folderCover(album(name, files))?.name
            assertEquals("Cover.JPEG", found("a", listOf("back.jpg", "Cover.JPEG")))
            assertEquals("Tears for Fears - Elemental (Front).jpg", found("b", listOf("Tears for Fears - Elemental (Front).jpg", "Tears for Fears - Elemental (Back).jpg", "CD.jpg")))
            assertEquals("AlbumArt_{1B2C}_Large.jpg", found("c", listOf("AlbumArt_{1B2C}_Large.jpg", "AlbumArt_{1B2C}_Small.jpg", "notes.png")))
            assertEquals("the hurting.webp", found("The Hurting", listOf("the hurting.webp", "booklet.png")))
            assertNull(found("d", listOf("scan1.jpg", "scan2.jpg")))
            // In a folder of scans, and for one disc of an album, in the album's own folder.
            val scans = album("Scanned", listOf("Scans/front.png", "Scans/back.png"))
            assertNotNull(folderArtwork(scans))
            val discs = album("Two Discs", listOf("folder.jpg", "CD 1/readme.txt", "Disc2/readme.txt"))
            assertNotNull(folderArtwork(File(discs, "CD 1/01.flac"), within = root))
            assertNotNull(folderArtwork(File(discs, "Disc2/01.flac"), within = discs))
            // Not past what was picked, and not up from a folder that is not a disc.
            assertNull(folderArtwork(File(discs, "CD 1/01.flac"), within = File(discs, "CD 1")))
            val nested = album("Artist", listOf("photo.jpg", "Album/readme.txt"))
            assertNull(folderArtwork(File(nested, "Album/01.flac"), within = root))
            for (name in listOf("CD1", "disc 2", "Disk_03", "Side A", "LP 2")) assertTrue(isDiscFolder(name), name)
            for (name in listOf("CD", "Discovery", "Side Effects", "1", "cd sampler 2004")) assertFalse(isDiscFolder(name), name)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun testAnAlbumOnTheServerTakesTheCoverBesideItsSongs() {
        // The same choice as on the phone, made from the names the server lists.
        assertEquals("Cover.JPEG", folderCoverName(among = listOf("back.jpg", "Cover.JPEG", "01.flac"), folder = "a"))
        assertEquals("Tears for Fears - Elemental (Front).jpg", folderCoverName(among = listOf("Tears for Fears - Elemental (Back).jpg", "CD.jpg", "Tears for Fears - Elemental (Front).jpg"), folder = "b"))
        assertEquals("AlbumArt_{1B2C}_Large.jpg", folderCoverName(among = listOf("AlbumArt_{1B2C}_Small.jpg", "AlbumArt_{1B2C}_Large.jpg", "notes.png"), folder = "c"))
        assertEquals("the hurting.webp", folderCoverName(among = listOf("booklet.png", "the hurting.webp"), folder = "The Hurting"))
        assertEquals("only.png", folderCoverName(among = listOf("only.png", "01.mp3"), folder = "e"))
        assertNull(folderCoverName(among = listOf("scan1.jpg", "scan2.jpg"), folder = "d"))
        assertNull(folderCoverName(among = listOf(".cover.jpg", "01.flac"), folder = "f"), "a hidden file is not a cover")

        // The folders to look in: the song's own, then for one disc the album's, never above what was added.
        assertEquals(listOf("Music/Elemental"), coverFolders(forFile = "Music/Elemental/01.flac", within = "Music"))
        assertEquals(listOf("Music/Two Discs/CD 1", "Music/Two Discs"), coverFolders(forFile = "Music/Two Discs/CD 1/01.flac", within = "Music"))
        assertEquals(listOf("Music/Two Discs/CD 1"), coverFolders(forFile = "Music/Two Discs/CD 1/01.flac", within = "Music/Two Discs/CD 1"))
        assertEquals(listOf("Music/Artist/Album"), coverFolders(forFile = "Music/Artist/Album/01.flac", within = "Music"), "only a disc folder looks up")
        assertEquals(listOf("Disc 2", ""), coverFolders(forFile = "Disc 2/01.flac", within = ""))
        assertEquals(listOf(""), coverFolders(forFile = "01.flac", within = ""))

        // A listing keeps its pictures apart. They are never offered as something to play.
        val account = CloudAccount(server = "https://example.org", user = "mira", appPassword = "p")
        val base = "/remote.php/dav/files/mira"
        val listing = ("<d:multistatus xmlns:d=\"DAV:\">" + listOf(
            "$base/Music/Elemental/" to true, "$base/Music/Elemental/01.flac" to false, "$base/Music/Elemental/Folder.JPG" to false,
            "$base/Music/Elemental/notes.txt" to false, "$base/Music/Elemental/Scans/" to true,
            "$base/Music/Elemental/../cover.jpg" to false, "$base/Music/Other/cover.jpg" to false,
        ).joinToString("") { (href, folder) ->
            "<d:response><d:href>$href</d:href><d:propstat><d:prop><d:resourcetype>${if (folder) "<d:collection/>" else ""}</d:resourcetype><d:getcontentlength>10</d:getcontentlength></d:prop></d:propstat></d:response>"
        } + "</d:multistatus>").toByteArray()
        val folder = parseCloudFolder(listing, account = account, path = "Music/Elemental")
        assertEquals(listOf("Music/Elemental/Scans", "Music/Elemental/01.flac"), folder.items.map { it.path })
        assertEquals(listOf("Music/Elemental/Folder.JPG"), folder.pictures.map { it.path })
        assertEquals(folder.items, parseCloudListing(listing, account = account, path = "Music/Elemental"))
    }

    @Test fun testACoverFromTheServerIsKeptOnThePhoneUntilItChanges() {
        val root = Fixture.makeRoot()
        try {
            val covers = KeptCovers(directory = File(root, "covers"))
            val jpeg = assertNotNull(EmbeddedArtwork.of(mime = "", bytes = bytesOf(0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3)))
            val png = assertNotNull(EmbeddedArtwork.of(mime = "", bytes = bytesOf(0x89, 0x50, 0x4E, 0x47, 4, 5, 6)))
            assertNull(covers.picture("Music/Elemental"))
            assertNull(covers.mark("Music/Elemental"))

            covers.keep(jpeg, mark = "cover.jpg 10 1", name = "Music/Elemental")
            assertEquals(jpeg, covers.picture("Music/Elemental"))
            assertEquals("cover.jpg 10 1", covers.mark("Music/Elemental"))
            assertEquals(jpeg, KeptCovers(directory = covers.directory).picture("Music/Elemental"), "it is still there when the app opens again")
            assertNull(covers.picture("Music/Other"), "each folder has its own")

            covers.keep(png, mark = "cover.png 12 2", name = "Music/Elemental")
            assertEquals(png, covers.picture("Music/Elemental"), "a changed picture replaces the one kept")
            assertEquals("cover.png 12 2", covers.mark("Music/Elemental"))

            val names = covers.directory.list()!!.toList()
            assertEquals(setOf("cover", "mark"), names.map { NSPath.pathExtension(it) }.toSet())
            assertTrue(
                names.all { name -> NSPath.deletingPathExtension(name).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } },
                "only hex from the folder's name reaches the file system: $names",
            )

            covers.forget("Music/Elemental")
            assertNull(covers.picture("Music/Elemental"))
            assertNull(covers.mark("Music/Elemental"))
        } finally {
            root.deleteRecursively()
        }
    }

    // MARK: Songs of one album

    private fun song(id: String, artist: String, album: String, albumArtist: String = "", folder: String, path: String = "x.mp3"): Track =
        sampleTrack(id = id, album = album, artist = artist, folder = folder).copy(albumArtist = albumArtist, relativePath = path)

    @Test fun testSongsOfOneAlbumLendEachOtherTheirCover() {
        val a = song("a", artist = "Alicia Keys", album = "Girl on Fire (Deluxe)", folder = "One")
        val b = song("b", artist = "Alicia Keys", album = "Girl On Fire", folder = "Two")
        val c = song("c", artist = "Alicia Keys feat. Maxwell", album = "Girl on Fire", albumArtist = "Alicia Keys", folder = "Three")
        val d = song("d", artist = "Someone", album = "Now 50", folder = "Now")
        val e = song("e", artist = "Someone Else", album = "Now 50", folder = "Now")
        val f = song("f", artist = "Other", album = "Girl On Fire", folder = "Four")
        val g = song("g", artist = "Alicia Keys", album = "Loose files", folder = "Loose files")
        val h = song("h", artist = "Alicia Keys", album = "Loose files", folder = "Loose files")
        val mates = AlbumMates(listOf(a, b, c, d, e, f, g, h))
        assertEquals(setOf("b", "c"), mates.others(a).map { it.rawValue }.toSet())
        assertEquals(listOf("e"), mates.others(d).map { it.rawValue }, "a collection holds together by its folder")
        assertTrue(mates.others(f).isEmpty(), "the same title by another artist is another album")
        assertTrue(mates.others(g).isEmpty(), "loose files are not an album")
        assertEquals(1, mates.others(a, limit = 1).size)
        assertTrue(AlbumMates(emptyList()).others(a).isEmpty())
    }

    @Test fun testNamesForALookupComeFromTheTagsOrTheFolders() {
        fun names(artist: String, album: String, path: String, albumArtist: String = ""): String? {
            val folder = NSPath.deletingLastPathComponent(path)
            return coverNames(song("a", artist = artist, album = album, albumArtist = albumArtist, folder = folder.ifEmpty { "Loose files" }, path = path))
                ?.let { it.first + " | " + it.second }
        }
        assertEquals("Alicia Keys | HERE", names("Alicia Keys", "HERE", "x.mp3"))
        assertEquals("A | C", names("A feat. B", "C", "x.mp3", albumArtist = "A"))
        assertEquals("Tears for Fears | The Hurting", names("Unknown artist", "The Hurting", "Tears for Fears/The Hurting/01.mp3"))
        assertEquals("Tears for Fears | The Hurting", names("Unknown artist", "1983 - The Hurting [FLAC]", "Music/Tears for Fears/1983 - The Hurting [FLAC]/01.flac"))
        assertEquals("Tears for Fears | The Hurting", names("Unknown artist", "Tears for Fears - The Hurting", "Tears for Fears - The Hurting/01.mp3"))
        assertEquals("Tears for Fears | Elemental", names("Unknown artist", "CD1", "Tears for Fears/Elemental/CD1/01.mp3"))
        assertEquals("Tears for Fears | Hits", names("Unknown artist", "Hits", "Hits/01 - Tears for Fears - Mad World.mp3"))
        // No telling whose or which: nothing is asked.
        assertNull(names("Unknown artist", "The Hurting", "Downloads/The Hurting/01.mp3"))
        assertNull(names("Unknown artist", "Night", "Night/untagged.mp3"))
        assertNull(names("Alicia Keys", "Loose files", "x.mp3"))
        assertNull(names("Unknown artist", "Loose files", "Artist - Song.mp3"))
    }

    @Test fun testPlainTitlesLoseYearsAndRipNotes() {
        assertEquals("Songs From The Big Chair", plainAlbumTitle("1985 - Songs From The Big Chair"))
        assertEquals("Songs From The Big Chair", plainAlbumTitle("(1985) Songs From The Big Chair [FLAC 24-96]"))
        assertEquals("Elemental", plainAlbumTitle("Elemental (1993) [Vinyl Rip]"))
        assertEquals("As I Am", plainAlbumTitle("As I Am (2007)"))
        assertEquals("As I Am", plainAlbumTitle("As I Am [320 kbps]"))
        // Titles that are numbers, or begin with one, stay whole.
        for (title in listOf("1989", "1984", "2001", "1962-1966", "25", "19", "1999 Remixes")) assertEquals(title, plainAlbumTitle(title))
    }

    // MARK: Online matches

    /** One release group in a reply: Swift's `(id:title:by:score:kind:)` tuple. */
    private data class Group(val id: String, val title: String, val by: String, val score: Int, val kind: String)

    private fun reply(rows: List<Group>): ByteArray {
        val groups = JsonArray(rows.map { row ->
            buildJsonObject {
                put("id", row.id)
                put("title", row.title)
                put("score", row.score)
                put("primary-type", row.kind)
                put("artist-credit", buildJsonArray { addJsonObject { put("name", row.by); putJsonObject("artist") { put("name", row.by) } } })
            }
        })
        return JsonObject(mapOf("release-groups" to groups)).toString().toByteArray()
    }

    @Test fun testOnlyTheAlbumThatWasAskedForIsTaken() {
        fun rank(artist: String, album: String, rows: List<Group>): List<String> =
            rankCoverMatches(reply(rows), artist = artist, album = album)
        // The right one is taken even when the database is less sure of it than of another.
        assertEquals(listOf("y"), rank("Tears for Fears", "The Hurting", listOf(Group("x", "The Hurting Kind", "Someone", 100, "Album"), Group("y", "The Hurting", "Tears for Fears", 78, "Album"))))
        // Spelled differently, it is still the one.
        assertEquals("a", rank("Tears For Fears", "Tears Roll Down (Greatest Hits 82-92)", listOf(Group("s", "Laid So Low (Tears Roll Down)", "Tears for Fears", 100, "Single"), Group("a", "Tears Roll Down: Greatest Hits 82–92", "Tears for Fears", 100, "Album"))).firstOrNull())
        assertEquals(listOf("a"), rank("JAY-Z feat. Alicia Keys", "Blueprint 3", listOf(Group("a", "The Blueprint 3", "Jay‐Z", 90, "Album"))))
        assertEquals(listOf("a"), rank("Beyonce", "I Am... Sasha Fierce", listOf(Group("a", "I Am… Sasha Fierce", "Beyoncé", 85, "Album"))))
        assertEquals(listOf("a"), rank("P!nk", "Funhouse", listOf(Group("a", "Funhouse", "P!nk", 100, "Album"))))
        assertEquals(listOf("a"), rank("Simon and Garfunkel", "Bookends", listOf(Group("a", "Bookends", "Simon & Garfunkel", 100, "Album"))))
        // Another album, however sure the database is.
        assertEquals(emptyList(), rank("Alicia Keys", "Unplugged", listOf(Group("a", "Unplugged", "Nirvana", 100, "Album"))))
        assertEquals(listOf("a"), rank("Queen", "Greatest Hits", listOf(Group("a", "Greatest Hits II", "Queen", 93, "Album"))), "with no better match, the nearest")
        assertEquals(listOf("a", "b"), rank("Queen", "Greatest Hits", listOf(Group("b", "Greatest Hits II", "Queen", 100, "Album"), Group("a", "Greatest Hits", "Queen", 90, "Album"))))
        assertEquals(emptyList(), rank("Alicia Keys", "HERE", listOf(Group("a", "Here Comes the Sun", "Alicia Keys", 100, "Album"))))
        // An album before a single of the same name, and a studio album before a live one.
        assertEquals(listOf("a", "s"), rank("Alicia Keys", "Girl on Fire", listOf(Group("s", "Girl on Fire", "Alicia Keys", 100, "Single"), Group("a", "Girl on Fire", "Alicia Keys", 100, "Album"))))
        // A collection by many, and an artist named in their own script.
        assertEquals(listOf("a"), rank("Someone", "Now That's What I Call Music", listOf(Group("a", "Now That’s What I Call Music", "Various Artists", 100, "Album"))))
        assertEquals(listOf("a"), rank("Utada Hikaru", "First Love", listOf(Group("a", "First Love", "宇多田ヒカル", 100, "Album"))))
        assertEquals(emptyList(), rank("Utada Hikaru", "First Love", listOf(Group("a", "First Love", "宇多田ヒカル", 60, "Album"))))
        // A reply about releases gives the release group each belongs to.
        val releases = """{"releases":[{"id":"r1","score":100,"title":"The Hurting","artist-credit":[{"name":"Tears for Fears"}],"release-group":{"id":"g1","primary-type":"Album"}},{"id":"r2","score":99,"title":"The Hurting","artist-credit":[{"name":"Tears for Fears"}],"release-group":{"id":"g1","primary-type":"Album"}}]}""".toByteArray()
        assertEquals(listOf("g1"), rankCoverMatches(releases, artist = "Tears for Fears", album = "The Hurting"))
        assertEquals(emptyList(), rankCoverMatches("oops".toByteArray(), artist = "A", album = "B"))
        assertEquals(emptyList(), rankCoverMatches(reply(emptyList()), artist = "A", album = "B"))
        assertEquals(emptyList(), rank("A", "", listOf(Group("a", "", "A", 100, "Album"))))
    }

    @Test fun testTheSecondCatalogueIsAskedWithWordsOnlyAndCheckedTheSame() {
        fun words(artist: String, album: String): String? =
            catalogueSearchURL(artist = artist, album = album)?.let { queryItem(it, "srsearch") }
        assertEquals("haswbstatement:P436 the blueprint 3 jay z", words("JAY-Z feat. Alicia Keys", "The Blueprint 3 (Deluxe Edition)"))
        // Nothing in a name is a search instruction.
        assertEquals("haswbstatement:P436 intitle secret x or haswbstatement p31 q5", words("x\" OR haswbstatement:P31=Q5", "-intitle:secret ~*"))
        assertNull(words("", "The Hurting"))
        assertNull(words("Tears for Fears", " "))
        val url = assertNotNull(catalogueSearchURL(artist = "A", album = "B"))
        assertEquals("www.wikidata.org", URI(url).host)
        assertEquals("https", URI(url).scheme)

        assertEquals(listOf("Q64089", "Q376611"), parseCatalogueSearch("""{"query":{"search":[{"title":"Q64089"},{"title":"P31"},{"title":"Q1|Q2"},{"title":"Q376611"}]}}""".toByteArray()))
        assertEquals(emptyList(), parseCatalogueSearch("""{"query":{"search":[]}}""".toByteArray()))
        assertNull(parseCatalogueSearch("<html>busy</html>".toByteArray()), "no answer is not an empty one")
        assertNull(catalogueEntriesURL(emptyList()))
        assertTrue(assertNotNull(catalogueEntriesURL(listOf("Q1", "Q2"))).contains("ids=Q1%7CQ2"))

        val song = "11111111-1111-4111-8111-111111111111"
        val album = "22222222-2222-4222-8222-222222222222"
        val other = "33333333-3333-4333-8333-333333333333"
        fun entry(id: String, label: String, about: String, group: String, aliases: String = "{}"): String =
            "\"$id\":" + """{"labels":{"en":{"language":"en","value":"$label"}},"aliases":$aliases,"descriptions":{"en":{"value":"$about"}},"claims":{"P31":[{"mainsnak":{"datavalue":{"value":{"id":"Q482994"}}}}],"P436":[{"mainsnak":{"datavalue":{"value":"$group","type":"string"}}},{"mainsnak":{"snaktype":"novalue"}}]}}"""
        val data = ("{\"entities\":{" + listOf(
            entry("Q1", "Girl on Fire", "2012 song by Alicia Keys", song),
            entry("Q2", "Girl on Fire", "2012 studio album by Alicia Keys", album),
            entry("Q3", "Girl on Fire", "2010 album by Somebody", other),
            entry("Q4", "Girl on Fire Tour", "concert tour by Alicia Keys", other),
            entry("Q5", "Other Name", "album by Alicia Keys", "44444444-4444-4444-8444-444444444444", aliases = """{"en":[{"value":"Girl On Fire"}]}"""),
            "\"Q6\":{\"missing\":\"\",\"labels\":[],\"descriptions\":[],\"aliases\":[]}",
        ).joinToString(",") + "}}").toByteArray()
        assertEquals(
            listOf(album, "44444444-4444-4444-8444-444444444444", song),
            rankCatalogueMatches(data, order = listOf("Q1", "Q2", "Q3", "Q4", "Q5", "Q6", "Q9"), artist = "Alicia Keys feat. Nicki Minaj", album = "Girl On Fire (Deluxe)"),
        )
        assertEquals(emptyList(), rankCatalogueMatches(data, order = listOf("Q2"), artist = "Nobody", album = "Girl On Fire"))
        assertEquals(emptyList(), rankCatalogueMatches("oops".toByteArray(), order = listOf("Q2"), artist = "Alicia Keys", album = "Girl On Fire"))
        // An id that is not one does not become part of an address.
        val bad = ("{\"entities\":{" + entry("Q1", "Girl on Fire", "album by Alicia Keys", "../../etc") + "}}").toByteArray()
        assertEquals(emptyList(), rankCatalogueMatches(bad, order = listOf("Q1"), artist = "Alicia Keys", album = "Girl on Fire"))
    }

    @Test fun testACoverIsAskedForInEverySizeTheArchiveHas() {
        assertEquals(listOf(
            "https://coverartarchive.org/release-group/1b022e01-4da6-387b-8658-8678046e4cef/front-500",
            "https://coverartarchive.org/release-group/1b022e01-4da6-387b-8658-8678046e4cef/front",
            "https://coverartarchive.org/release-group/1b022e01-4da6-387b-8658-8678046e4cef/front-1200",
            "https://coverartarchive.org/release-group/1b022e01-4da6-387b-8658-8678046e4cef/front-250",
        ), coverImageURLs(releaseGroup = "1b022e01-4da6-387b-8658-8678046e4cef"))
        assertEquals(emptyList(), coverImageURLs(releaseGroup = "../etc"))
        assertEquals(emptyList(), coverImageURLs(releaseGroup = ""))
    }

    // MARK: How long a file plays

    @Test fun testLengthIsReadFromEveryKindOfHeader() {
        // The demo recordings, against what ffprobe says of them.
        for ((name, seconds) in listOf("drift.m4a" to 22.588, "glass.mp3" to 17.297, "orbit.flac" to 20.426)) {
            assertEquals(seconds, assertNotNull(audioDuration(file = File(Fixture.audio, name))), 0.06, name)
        }
        fun chunk(id: String, body: ByteArray, size: (Int) -> ByteArray): ByteArray = id.toByteArray() + size(body.size) + body + ByteArray(body.size % 2)
        // Two seconds of 8 kHz, 16-bit, mono.
        var format = bytesOf(1, 0, 1, 0) + l32(8000)
        format += l32(16_000) + bytesOf(2, 0, 16, 0)
        val wav = "RIFF".toByteArray() + l32(0) + "WAVE".toByteArray() + chunk("fmt ", format, this::l32) + chunk("LIST", "INFO".toByteArray(), this::l32) + chunk("data", ByteArray(32_000), this::l32)
        assertEquals(2.0, assertNotNull(audioDuration(data = wav)), 0.001)
        // Three seconds at 44100, whose rate is an eighty-bit float.
        val rate = bytesOf(0x40, 0x0E, 0xAC, 0x44, 0, 0, 0, 0, 0, 0)
        val common = bytesOf(0, 2) + b32(132_300) + bytesOf(0, 16) + rate
        val aiff = "FORM".toByteArray() + b32(0) + "AIFF".toByteArray() + chunk("COMM", common, this::b32) + chunk("SSND", ByteArray(8), this::b32)
        assertEquals(3.0, assertNotNull(audioDuration(data = aiff)), 0.001)
        // An MP3 with no length in it, worked out from 128 kbit/s: 16 000 bytes are a second.
        val frame = bytesOf(0xFF, 0xFB, 0x90, 0x00) + ByteArray(413)
        var mp3 = ByteArray(0)
        repeat(40) { mp3 += frame }
        assertEquals(mp3.size.toDouble() / 16_000, assertNotNull(audioDuration(data = mp3)), 0.001)
        // The same with a tag in front of it, which is not sound.
        assertEquals(mp3.size.toDouble() / 16_000, assertNotNull(audioDuration(data = tag(3, text("TIT2", "Shout") + ByteArray(5000)) + mp3)), 0.001)
        // A count of frames in the first one is exact.
        val counted = frame.prefix(36) + "Xing".toByteArray() + b32(1) + b32(1000) + ByteArray(300)
        assertEquals(1000.0 * 1152 / 44_100, assertNotNull(audioDuration(data = counted + mp3)), 0.001)
        // An Opus stream: the last page says 96 312 samples, the first says 312 are not heard.
        val opus = "OggS".toByteArray() + bytesOf(0, 2) + ByteArray(20) + bytesOf(1, 19) + "OpusHead".toByteArray() + bytesOf(1, 2, 0x38, 0x01) + ByteArray(7)
        val last = "OggS".toByteArray() + bytesOf(0, 4) + bytesOf(0x38, 0x78, 0x01, 0, 0, 0, 0, 0) + ByteArray(12) + bytesOf(1, 4, 1, 2, 3, 4)
        assertEquals(2.0, assertNotNull(audioDuration(data = opus + last)), 0.001)

        // Nothing to go on is no answer, and no bytes make it fall.
        assertNull(audioDuration(data = ByteArray(0)))
        assertNull(audioDuration(data = "plain text that is not sound at all".toByteArray()))
        assertNull(audioDuration(file = File(Fixture.audio, "missing.flac")))
        for (data in listOf(wav, aiff, mp3, counted, opus + last, m4a())) {
            for (cut in 0 until minOf(data.size, 2000) step 13) audioDuration(data = data.prefix(cut))
            val bent = data.copyOf()
            for (index in 0 until minOf(bent.size, 400) step 3) {
                val was = bent[index]
                bent[index] = 0xFF.toByte()
                audioDuration(data = bent.copyOf())
                bent[index] = was
            }
        }
    }
}

private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

private fun ByteArray.prefix(count: Int): ByteArray = copyOf(minOf(count, size))

/** A query item's value, as `URLComponents.queryItems` gives it: percent-decoded, a "+" left as it is. */
private fun queryItem(url: String, name: String): String? {
    val query = URI(url).rawQuery ?: return null
    for (part in query.split('&')) {
        val equals = part.indexOf('=')
        val key = if (equals < 0) part else part.substring(0, equals)
        if (URLDecoder.decode(key.replace("+", "%2B"), Charsets.UTF_8) != name) continue
        return if (equals < 0) "" else URLDecoder.decode(part.substring(equals + 1).replace("+", "%2B"), Charsets.UTF_8)
    }
    return null
}
