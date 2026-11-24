package app.fit100companion.protocol.assist

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * IDO's EPO.DAT container and the `.pgl` header (`fit100-companion-agps/report.md`, section 7).
 * The layout was checked byte for byte against IDO's own native merge of four real files; these
 * tests pin it with synthetic files, since the real ones are a subscriber's data.
 */
class AssistFilesTest {
    private fun hex(text: String) = text.split(' ').filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `the container is a 6-byte header, one 38-byte entry per file, then the files unchanged`() {
        val a = ByteArray(5) { (0xA0 + it).toByte() }
        val b = ByteArray(3) { (0xB0 + it).toByte() }
        val container = EpoContainer.build(listOf("f1e1J3.pgl" to a, "x.pgl" to b))

        val indexEnd = 6 + 38 * 2
        assertEquals(indexEnd + 8, container.size)
        assertContentEquals(hex("10 02") + byteArrayOf((indexEnd + 8).toByte(), 0, 0, 0), container.copyOfRange(0, 6), "marker, count, total size")
        val first = container.copyOfRange(6, 44)
        assertContentEquals("f1e1J3.pgl".toByteArray() + ByteArray(20), first.copyOfRange(0, 30), "the name, zero-padded to 30 bytes")
        assertContentEquals(byteArrayOf(indexEnd.toByte(), 0, 0, 0, 5, 0, 0, 0), first.copyOfRange(30, 38), "offset and size, little-endian")
        val second = container.copyOfRange(44, 82)
        assertContentEquals(byteArrayOf((indexEnd + 5).toByte(), 0, 0, 0, 3, 0, 0, 0), second.copyOfRange(30, 38))
        assertContentEquals(a + b, container.copyOfRange(indexEnd, container.size), "the files follow the index, in its order")
    }

    @Test
    fun `the four-file layout matches the sizes of IDO's reference run`() {
        // The reference: J 3903, G 20495, E 20687, C 24223 bytes gave 69466 bytes, entries at 158, 4061, 24556, 45243.
        val sizes = listOf(3903, 20495, 20687, 24223)
        val files = IcoeAssist.FILES.zip(sizes).map { (name, size) -> name to ByteArray(size) }
        val container = EpoContainer.build(files)
        assertEquals(69466, container.size)
        val entries = EpoContainer.entries(container)
        assertEquals(IcoeAssist.FILES, entries.map { it.name })
        assertEquals(listOf(158, 4061, 24556, 45243), entries.map { it.offset })
        assertEquals(sizes, entries.map { it.size })
    }

    @Test
    fun `a container reads back, and broken ones are refused`() {
        val container = EpoContainer.build(listOf("one.pgl" to ByteArray(10) { it.toByte() }))
        assertEquals(listOf("one.pgl"), EpoContainer.entries(container).map { it.name })
        assertFailsWith<IllegalArgumentException> { EpoContainer.entries(container.copyOf(container.size - 1)) }
        assertFailsWith<IllegalArgumentException> { EpoContainer.entries(byteArrayOf(0x11) + container.copyOfRange(1, container.size)) }
    }

    @Test
    fun `names must fit an entry, differ, and be printable ASCII`() {
        assertFailsWith<IllegalArgumentException> { EpoContainer.build(emptyList()) }
        assertFailsWith<IllegalArgumentException> { EpoContainer.build(listOf("a".repeat(30) to ByteArray(1))) }
        assertFailsWith<IllegalArgumentException> { EpoContainer.build(listOf("a.pgl" to ByteArray(1), "a.pgl" to ByteArray(1))) }
        assertFailsWith<IllegalArgumentException> { EpoContainer.build(listOf("ä.pgl" to ByteArray(1))) }
        assertEquals(1, EpoContainer.entries(EpoContainer.build(listOf("a".repeat(29) to ByteArray(1)))).size)
    }

    @Test
    fun `a pgl header carries its generation time big-endian`() {
        val header = hex("01 00 6a fe b7 3f 12 00") + ByteArray(120)
        val file = PglFile("f1e1G3.pgl", header)
        assertEquals(0x6AFEB73FL, file.generatedAtEpochSeconds, "2015-11-19 08:45:51 UTC, two minutes before the server's Last-Modified")
        assertNull(file.problem())
    }

    @Test
    fun `files that are not pgl files are named as such`() {
        assertTrue(PglFile("a", ByteArray(10)).problem()!!.contains("only 10 bytes"))
        assertTrue(PglFile("a", ByteArray(PglFile.MAX_SIZE + 1) { 1 }).problem()!!.contains("more than"))
        assertTrue(PglFile("a", hex("02 00 6a fe b7 3f") + ByteArray(100)).problem()!!.contains("header"))
        assertNull(PglFile("a", hex("01 00 00 00 00 01") + ByteArray(100)).generatedAtEpochSeconds, "1970 is no generation time")
    }
}
