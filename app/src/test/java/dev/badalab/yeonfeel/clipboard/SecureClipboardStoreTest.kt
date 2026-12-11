package dev.badalab.yeonfeel.clipboard

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SecureClipboardStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** 암호화 대신 평문 줄로 쓰는 코덱. [readable]을 끄면 Keystore 복호화 실패처럼 null을 돌려준다. */
    private class FakeCodec : ClipboardCodec {
        var readable = true
        var failNextEncode = false
        var legacyDropped = false

        override fun encode(entries: List<ClipboardHistory.Entry>): ByteArray {
            if (failNextEncode) {
                failNextEncode = false
                error("keystore unavailable")
            }
            return (HEADER + entries.joinToString("\n") { "${it.text}\t${it.addedAt}\t${it.pinned}" })
                .toByteArray(Charsets.UTF_8)
        }

        override fun decode(bytes: ByteArray): ClipboardCodec.Decoded? {
            if (!readable) return null
            val text = bytes.toString(Charsets.UTF_8)
            val legacy = text.startsWith(LEGACY_HEADER)
            if (!legacy && !text.startsWith(HEADER)) return null
            val body = text.removePrefix(if (legacy) LEGACY_HEADER else HEADER)
            val entries = body.lines().filter { it.isNotEmpty() }.map { line ->
                val (t, addedAt, pinned) = line.split("\t")
                ClipboardHistory.Entry(t, addedAt.toLong(), pinned.toBoolean())
            }
            return ClipboardCodec.Decoded(entries, legacyKey = legacy)
        }

        override fun dropLegacyKey() {
            legacyDropped = true
        }

        companion object {
            const val HEADER = "FAKE\n"
            const val LEGACY_HEADER = "LEGACY\n"
        }
    }

    private val codec = FakeCodec()

    private fun store() = SecureClipboardStore(tmp.root, codec) { _, _ -> }

    private val mainFile get() = File(tmp.root, SecureClipboardStore.FILE_NAME)
    private val unreadableFile
        get() = File(tmp.root, SecureClipboardStore.FILE_NAME + SecureClipboardStore.UNREADABLE_SUFFIX)

    private fun entry(text: String, addedAt: Long = 0, pinned: Boolean = false) =
        ClipboardHistory.Entry(text, addedAt, pinned)

    private fun decodedTexts(file: File): List<String> =
        codec.decode(file.readBytes())!!.entries.map { it.text }

    @Test
    fun `복호화에 실패한 파일은 다음 저장이 덮어쓰지 않는다`() {
        assertTrue(store().save(listOf(entry("old"))))
        val original = mainFile.readBytes()

        codec.readable = false
        val ime = store()
        assertNull(ime.loadIfChanged())
        assertTrue(ime.save(listOf(entry("new"))))

        assertArrayEquals(original, unreadableFile.readBytes())
        codec.readable = true
        assertEquals(listOf("new"), decodedTexts(mainFile))
    }

    @Test
    fun `읽지 못한 파일은 다음 로드에서 다시 읽는다`() {
        assertTrue(store().save(listOf(entry("old"))))

        codec.readable = false
        val ime = store()
        assertNull(ime.loadIfChanged())

        codec.readable = true
        val loaded = ime.loadIfChanged()
        assertNotNull(loaded)
        assertFalse(loaded!!.recovered)
        assertEquals(listOf("old"), loaded.entries.map { it.text })
    }

    @Test
    fun `옮겨 둔 파일이 읽히면 지금 파일과 합쳐 저장하고 지운다`() {
        assertTrue(store().save(listOf(entry("old", pinned = true))))
        codec.readable = false
        val ime = store()
        assertNull(ime.loadIfChanged())
        assertTrue(ime.save(listOf(entry("new"))))

        codec.readable = true
        val loaded = ime.loadIfChanged()
        assertNotNull(loaded)
        assertTrue(loaded!!.recovered)
        assertEquals(listOf("new", "old"), loaded.entries.map { it.text })
        assertTrue(loaded.entries.last().pinned)
        assertEquals(listOf("new", "old"), decodedTexts(mainFile))
        assertFalse(unreadableFile.exists())
    }

    @Test
    fun `합친 결과를 쓰지 못하면 되찾은 항목을 넘기지 않고 다음 로드에서 다시 합친다`() {
        assertTrue(store().save(listOf(entry("old"))))
        codec.readable = false
        val ime = store()
        assertNull(ime.loadIfChanged())
        assertTrue(ime.save(listOf(entry("new"))))

        codec.readable = true
        codec.failNextEncode = true
        assertNull(ime.loadIfChanged())
        assertTrue(unreadableFile.exists())
        assertEquals(listOf("new"), decodedTexts(mainFile))

        val loaded = ime.loadIfChanged()
        assertNotNull(loaded)
        assertTrue(loaded!!.recovered)
        assertEquals(listOf("new", "old"), decodedTexts(mainFile))
        assertFalse(unreadableFile.exists())
    }

    @Test
    fun `옮겨 둔 파일이 있으면 읽지 못한 파일을 지우지 않고 저장을 포기한다`() {
        assertTrue(store().save(listOf(entry("first"))))
        codec.readable = false
        assertTrue(store().save(listOf(entry("second"))))
        val setAside = unreadableFile.readBytes()
        val current = mainFile.readBytes()

        val ime = store()
        assertNull(ime.loadIfChanged())
        assertFalse(ime.save(listOf(entry("third"))))

        assertArrayEquals(setAside, unreadableFile.readBytes())
        assertArrayEquals(current, mainFile.readBytes())
    }

    @Test
    fun `옮긴 뒤 쓰기에 실패해도 초기화로 보지 않고 옮긴 파일을 보존한다`() {
        assertTrue(store().save(listOf(entry("old"))))
        val original = mainFile.readBytes()

        codec.readable = false
        val ime = store()
        assertNull(ime.loadIfChanged())
        codec.failNextEncode = true
        assertFalse(ime.save(listOf(entry("new"))))

        assertNull(ime.loadIfChanged())
        assertArrayEquals(original, unreadableFile.readBytes())
    }

    @Test
    fun `구키로 읽은 파일은 새 키로 다시 저장하고 구키를 지운다`() {
        mainFile.writeBytes((FakeCodec.LEGACY_HEADER + "old\t5\tfalse").toByteArray(Charsets.UTF_8))

        val loaded = store().loadIfChanged()
        assertNotNull(loaded)
        assertFalse(loaded!!.recovered)
        assertEquals(listOf("old"), loaded.entries.map { it.text })
        assertFalse(codec.decode(mainFile.readBytes())!!.legacyKey)
        assertTrue(codec.legacyDropped)
    }

    @Test
    fun `다른 인스턴스가 초기화하면 빈 이력으로 대체하고 옮겨 둔 파일도 지운다`() {
        assertTrue(store().save(listOf(entry("old"))))
        codec.readable = false
        val ime = store()
        assertNull(ime.loadIfChanged())
        assertTrue(ime.save(listOf(entry("new"))))
        codec.readable = true

        store().clear()

        val loaded = ime.loadIfChanged()
        assertNotNull(loaded)
        assertFalse(loaded!!.recovered)
        assertTrue(loaded.entries.isEmpty())
        assertFalse(unreadableFile.exists())
    }

    @Test
    fun `자기가 쓴 변경은 다시 읽지 않는다`() {
        val ime = store()
        assertNotNull(ime.loadIfChanged())
        assertTrue(ime.save(listOf(entry("a"))))
        assertNull(ime.loadIfChanged())
    }
}
