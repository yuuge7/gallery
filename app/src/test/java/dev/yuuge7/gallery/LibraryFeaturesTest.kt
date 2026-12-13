package dev.yuuge7.gallery

import dev.yuuge7.gallery.data.AlbumSort
import dev.yuuge7.gallery.data.KindFilter
import dev.yuuge7.gallery.data.MediaSource
import dev.yuuge7.gallery.data.MotionPhoto
import dev.yuuge7.gallery.data.library.DuplicateFinder
import dev.yuuge7.gallery.data.library.ImageHash
import dev.yuuge7.gallery.data.library.Likeness
import dev.yuuge7.gallery.data.library.MediaInfoEntity
import dev.yuuge7.gallery.data.library.PlaceNames
import dev.yuuge7.gallery.data.library.TextCleaner
import dev.yuuge7.gallery.data.sortedFor
import dev.yuuge7.gallery.ui.Route
import dev.yuuge7.gallery.ui.RouteCodec
import dev.yuuge7.gallery.widget.WidgetConfig
import dev.yuuge7.gallery.widget.WidgetKind
import dev.yuuge7.gallery.widget.WidgetShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime
import java.util.zip.GZIPOutputStream

class LibraryFeaturesTest {
    private fun gradient(w: Int, h: Int, flip: Boolean = false) = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val v = (x * 255 / (w - 1) + y * 40 / h).coerceIn(0, 255)
        if (flip) 255 - v else v
    }

    @Test
    fun dHashIsStableAcrossSizesAndDiffersForDifferentPictures() {
        val a = ImageHash.dHash(gradient(128, 96), 128, 96)
        val resized = ImageHash.dHash(gradient(64, 48), 64, 48)
        val other = ImageHash.dHash(gradient(128, 96, flip = true), 128, 96)
        assertTrue(ImageHash.distance(a, resized) <= DuplicateFinder.EXACT_DISTANCE)
        assertTrue(ImageHash.distance(a, other) > DuplicateFinder.SIMILAR_DISTANCE)
    }

    @Test
    fun sharpnessIsHigherForEdgesThanForFlatImages() {
        val flat = IntArray(32 * 32) { 128 }
        val checker = IntArray(32 * 32) { i -> if ((i % 32 + i / 32) % 2 == 0) 0 else 255 }
        assertEquals(0f, ImageHash.sharpness(flat, 32, 32))
        assertTrue(ImageHash.sharpness(checker, 32, 32) > 1000f)
    }

    private fun info(id: Long, hash: Long, sharp: Float = 10f, tiny: ByteArray? = null, color: Int? = null) =
        MediaInfoEntity(id, 0, hash, sharp, tiny, null, null, null, null, false, color)

    @Test
    fun duplicatesGroupCopiesAndBurstsButKeepUserAnswers() {
        val t = LocalDateTime.of(2026, 5, 1, 12, 0)
        val items = listOf(
            item(1, t).copy(width = 4000, height = 3000, size = 5_000_000),
            item(2, t.plusDays(30)).copy(width = 2000, height = 1500, size = 900_000), // a resized copy, much later
            item(3, t.plusSeconds(20)), // a burst shot, a bit different
            item(4, t.plusDays(60)), // unrelated
            item(5, t.plusDays(90), favorite = true).copy(width = 100, height = 100), // copy of 4, favorite
        )
        val base = 0x0F0F_0F0F_0F0F_0F0FL
        val infos = mapOf(
            1L to info(1, base),
            2L to info(2, base xor 0b11), // distance 2
            3L to info(3, base xor 0xFF), // distance 8, 20 s later
            4L to info(4, 0x7777_0000_1234_5678L),
            5L to info(5, 0x7777_0000_1234_5679L),
        ).mapValues { (id, v) -> v.copy(dateModified = items.first { it.id == id }.dateModified) }

        val groups = DuplicateFinder.find(items, infos)
        assertEquals(2, groups.size)
        val first = groups.first { g -> g.items.any { it.id == 1L } }
        assertEquals(listOf(1L, 3L, 2L).toSet(), first.items.map { it.id }.toSet())
        assertEquals(1L, first.best.id) // most pixels
        val second = groups.first { g -> g.items.any { it.id == 4L } }
        assertEquals(5L, second.best.id) // a favorite wins over pixels
        assertTrue(second.exact)

        // "Not duplicates" splits them apart.
        val after = DuplicateFinder.find(items, infos, notDuplicates = setOf(4L to 5L))
        assertTrue(after.none { g -> g.items.any { it.id == 4L } })
    }

    private fun tinyOf(f: (Int, Int) -> Int) =
        ByteArray(ImageHash.TINY * ImageHash.TINY) { i -> f(i % ImageHash.TINY, i / ImageHash.TINY).coerceIn(0, 255).toByte() }

    @Test
    fun tinyImagesTellCopiesEditsAndLookalikesApart() {
        val photo = tinyOf { x, y -> 20 + x * 9 + y * 4 }
        val resaved = tinyOf { x, y -> 20 + x * 9 + y * 4 + (x + y) % 3 - 1 }
        val brighter = tinyOf { x, y -> 60 + x * 11 + y * 5 }
        // Same layout, different content: rows of text in other places.
        val screenA = tinyOf { _, y -> if (y % 4 == 1) 200 else 30 }
        val screenB = tinyOf { x, y -> if ((y + x / 8) % 4 == 3) 200 else 30 }
        assertEquals(Likeness.Copy, ImageHash.likeness(photo, resaved))
        assertEquals(Likeness.Alike, ImageHash.likeness(photo, brighter))
        assertEquals(Likeness.Different, ImageHash.likeness(screenA, screenB))
        assertNull(ImageHash.likeness(photo, null))
        // Two dark, featureless shots are alike; dark and bright flat ones are not.
        assertEquals(Likeness.Alike, ImageHash.likeness(tinyOf { _, _ -> 3 }, tinyOf { x, _ -> 7 + x % 2 }))
        assertEquals(Likeness.Different, ImageHash.likeness(tinyOf { _, _ -> 3 }, tinyOf { _, _ -> 240 }))

        val t = LocalDateTime.of(2026, 5, 1, 12, 0)
        val items = listOf(item(1, t), item(2, t.plusDays(1)), item(3, t.plusDays(2)), item(4, t.plusDays(3)))
        val infos = mapOf(
            1L to info(1, 99L, tiny = photo),
            2L to info(2, 99L, tiny = brighter), // an edited copy
            3L to info(3, 7L, tiny = screenA),
            4L to info(4, 7L, tiny = screenB), // same coarse hash, different screen
        ).mapValues { (id, v) -> v.copy(dateModified = items.first { it.id == id }.dateModified) }
        val groups = DuplicateFinder.find(items, infos)
        assertEquals(1, groups.size)
        assertEquals(setOf(1L, 2L), groups.single().items.map { it.id }.toSet())
        assertTrue(!groups.single().exact)
    }

    @Test
    fun sameLayoutInOtherColorsIsNotADuplicate() {
        // The audit case: one layout (a white box on a plain background) in red, blue and olive,
        // years apart. The gray tiny images correlate perfectly; only the colors tell them apart.
        val layout = tinyOf { x, y -> if (x in 2..8 && y in 2..7) 250 else 110 }
        val brighter = tinyOf { x, y -> if (x in 2..8 && y in 2..7) 255 else 150 }
        val t = LocalDateTime.of(2015, 3, 1, 9, 0)
        val items = listOf(
            item(1, t), item(2, t.plusYears(4)), item(3, t.plusYears(4)), // blue; red and its copy
            item(4, t.plusYears(11)), item(5, t.plusYears(11)), // olive and its copy
            item(6, t.plusYears(4).plusDays(3)), // red, brightened by an edit days later
        )
        val red = 0xD27070
        val infos = mapOf(
            1L to info(1, 99L, tiny = layout, color = 0x7070D2),
            2L to info(2, 99L, tiny = layout, color = red),
            3L to info(3, 99L, tiny = layout, color = red),
            4L to info(4, 99L, tiny = layout, color = 0x909047),
            5L to info(5, 99L, tiny = layout, color = 0x909047),
            6L to info(6, 99L, tiny = brighter, color = 0xE0806E),
        ).mapValues { (id, v) -> v.copy(dateModified = items.first { it.id == id }.dateModified) }

        val groups = DuplicateFinder.find(items, infos)
        assertEquals(setOf(setOf(2L, 3L, 6L), setOf(4L, 5L)), groups.map { g -> g.items.map { it.id }.toSet() }.toSet())
        assertTrue("byte-identical copies stay Copies", groups.first { g -> g.items.any { it.id == 4L } }.exact)

        // Gray, dark or unknown colors never block a match: black-and-white edits and old rows.
        assertTrue(!ImageHash.colorsClash(0x808080, red))
        assertTrue(!ImageHash.colorsClash(0x100505, 0x05100F))
        assertTrue(!ImageHash.colorsClash(null, red))
        assertTrue(ImageHash.colorsClash(0x7070D2, red))
        assertEquals(0x102030, ImageHash.meanColor(intArrayOf(0xFF000000.toInt() or 0x102030, 0x102030)))
    }

    @Test
    fun videosAndStaleFingerprintsAreNeverDuplicates() {
        val t = LocalDateTime.of(2026, 5, 1, 12, 0)
        val items = listOf(item(1, t, video = true), item(2, t, video = true), item(3, t).copy(dateModified = 9), item(4, t))
        val infos = items.associate { it.id to info(it.id, 42L) } // item 3 changed since (dateModified 9 ≠ 0)
        assertTrue(DuplicateFinder.find(items, infos).isEmpty())
    }

    @Test
    fun nearestPlaceFromTheBundledFormat() {
        val text = "44.432\t26.106\tBucharest\tRomania\t1877155\n" +
            "51.509\t-0.126\tLondon\tUnited Kingdom\t8961989\n" +
            "42.983\t-81.233\tLondon\tCanada\t422324\n"
        val gz = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(text.toByteArray()) } }.toByteArray()
        val places = PlaceNames.load(gz.inputStream())
        assertEquals("Bucharest, Romania", places.nearest(44.45, 26.08))
        assertEquals("London, United Kingdom", places.nearest(51.5, -0.1))
        assertEquals("London, Canada", places.nearest(43.0, -81.2))
        assertNull(places.nearest(0.0, 0.0))
        assertNull(places.nearest(30.0, -40.0)) // mid-Atlantic
    }

    @Test
    fun bundledPlaceListLoads() {
        val file = listOf("src/main/assets/geo/cities.dat", "app/src/main/assets/geo/cities.dat").map(::File).first { it.isFile }
        val places = file.inputStream().use(PlaceNames::load)
        assertTrue(places.size > 30_000)
        assertEquals("Paris, France", places.nearest(48.857, 2.352))
        assertEquals("Paris, France", places.nearest(48.84, 2.29)) // the 15th arrondissement
        assertEquals("Bucharest, Romania", places.nearest(44.43, 26.10))
    }

    private fun motionFile(xmp: String, video: ByteArray): ByteArray {
        val jpeg = "ÿØ head <x:xmpmeta>$xmp</x:xmpmeta> pixels pixels pixels ÿÙ".toByteArray(Charsets.ISO_8859_1)
        return jpeg + video
    }

    private val mp4 = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte()) + ByteArray(100) { 7 }

    private fun locate(file: ByteArray) = MotionPhoto.locate(file.copyOf(minOf(file.size, MotionPhoto.HEAD_BYTES)), file.size.toLong()) { off, len ->
        if (off < 0 || off + len > file.size) null else file.copyOfRange(off.toInt(), (off + len).toInt())
    }

    @Test
    fun motionPhotoVideoIsFoundFromEitherMarker() {
        val container = motionFile(
            """Camera:MotionPhoto="1" <Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary"/>""" +
                """<Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${mp4.size}"/>""",
            mp4,
        )
        assertEquals((container.size - mp4.size).toLong(), locate(container))

        val micro = motionFile("""GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${mp4.size}"""", mp4)
        assertEquals((micro.size - mp4.size).toLong(), locate(micro))

        assertNull(locate(motionFile("""Camera:MotionPhoto="0"""", mp4)))
        // Flagged with a wrong length: not trusted; the ftyp search finds it.
        val wrong = motionFile("""Camera:MotionPhoto="1" <Container:Item Item:Semantic="MotionPhoto" Item:Length="5"/>""", mp4)
        assertNull(locate(wrong))
        assertEquals((wrong.size - mp4.size).toLong(), MotionPhoto.findFtyp(wrong, 4))
    }

    @Test
    fun newRoutesAndWidgetSettingsSurviveEncoding() {
        listOf(
            Route.Album(MediaSource.UserAlbum(7, "Trip: Rome | 2024")),
            Route.Album(MediaSource.Place("Bucharest, Romania")),
            Route.Duplicates,
            Route.Places,
        ).forEach { assertEquals(it, RouteCodec.decode(RouteCodec.encode(it))) }

        listOf(
            WidgetConfig(WidgetKind.Memories, WidgetShape.Flower),
            WidgetConfig(WidgetKind.People, WidgetShape.Circle, people = listOf(3, 9)),
            WidgetConfig(WidgetKind.People, people = listOf(3), photos = listOf(40, 41)),
            WidgetConfig(WidgetKind.Album, WidgetShape.Arch, source = MediaSource.Folder(5, "A|B", "Pictures/A|B/")),
            WidgetConfig(WidgetKind.Album, source = MediaSource.UserAlbum(2, "x")),
        ).forEach { assertEquals(it, WidgetConfig.decode(it.encode())) }
        assertNull(WidgetConfig.decode("Nope|Circle|"))
        // Widgets saved before photos could be picked still read.
        assertEquals(WidgetConfig(WidgetKind.People, WidgetShape.Circle, people = listOf(3, 9)), WidgetConfig.decode("People|Circle|3,9"))
    }

    @Test
    fun albumSortAndFilter() {
        val t = LocalDateTime.of(2026, 1, 1, 0, 0)
        val list = listOf(
            item(1, t.plusDays(3), name = "b.jpg").copy(size = 10),
            item(2, t.plusDays(2), name = "A.mp4", video = true).copy(size = 30),
            item(3, t.plusDays(1), name = "c.jpg").copy(size = 20),
        )
        assertEquals(listOf(3L, 2L, 1L), list.sortedFor(AlbumSort.Oldest, KindFilter.All).map { it.id })
        assertEquals(listOf(2L, 1L, 3L), list.sortedFor(AlbumSort.Name, KindFilter.All).map { it.id })
        assertEquals(listOf(2L, 3L, 1L), list.sortedFor(AlbumSort.Largest, KindFilter.All).map { it.id })
        assertEquals(listOf(1L, 3L), list.sortedFor(AlbumSort.Newest, KindFilter.Photos).map { it.id })
        assertEquals(listOf(2L), list.sortedFor(AlbumSort.Newest, KindFilter.Videos).map { it.id })
    }

    @Test
    fun recognizedTextDropsNoise() {
        assertEquals("TOTAL 12.50 Coffee", TextCleaner.clean("TOTAL  12.50\n| Coffee ."))
        assertNull(TextCleaner.clean(" - . ; "))
    }
}
