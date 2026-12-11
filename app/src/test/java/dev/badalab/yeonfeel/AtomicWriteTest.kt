package dev.badalab.yeonfeel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AtomicWriteTest {

    @get:Rule
    val dir = TemporaryFolder()

    private val target get() = File(dir.root, "data.bin")
    private val tmp get() = File(dir.root, "data.bin.tmp")

    @Test
    fun `파일이 없으면 새로 만든다`() {
        assertTrue(writeAtomically(target, tmp) { it.writeText("new") })
        assertEquals("new", target.readText())
        assertFalse(tmp.exists())
    }

    @Test
    fun `있는 파일은 새 내용으로 교체한다`() {
        target.writeText("old")
        assertTrue(writeAtomically(target, tmp) { it.writeText("new") })
        assertEquals("new", target.readText())
        assertFalse(tmp.exists())
    }

    @Test
    fun `쓰기가 실패하면 예외를 올리고 기존 파일을 건드리지 않는다`() {
        target.writeText("old")
        try {
            writeAtomically(target, tmp) {
                it.writeText("partial")
                error("disk full")
            }
            fail("예외가 올라와야 한다")
        } catch (e: IllegalStateException) {
            assertEquals("disk full", e.message)
        }
        assertEquals("old", target.readText())
    }

    @Test
    fun `rename이 실패하면 대상을 지우고 다시 시도한다`() {
        // 빈 디렉터리 위로는 파일을 rename 할 수 없지만 지울 수는 있다.
        assertTrue(target.mkdir())
        assertTrue(writeAtomically(target, tmp) { it.writeText("new") })
        assertTrue(target.isFile)
        assertEquals("new", target.readText())
        assertFalse(tmp.exists())
    }

    @Test
    fun `대상을 지울 수도 없으면 false를 돌려준다`() {
        // 비어 있지 않은 디렉터리는 rename 대상도 되지 않고 지워지지도 않는다.
        assertTrue(target.mkdir())
        File(target, "child").writeText("keep")
        assertFalse(writeAtomically(target, tmp) { it.writeText("new") })
        assertTrue(target.isDirectory)
        assertEquals("keep", File(target, "child").readText())
    }
}
