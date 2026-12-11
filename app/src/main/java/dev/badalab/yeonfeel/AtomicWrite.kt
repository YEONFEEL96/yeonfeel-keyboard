package dev.badalab.yeonfeel

import java.io.File

/**
 * [write]로 [tmp]를 채운 뒤 [target]으로 rename 해 통째로 교체한다. 쓰기 도중 프로세스가 죽어도
 * [target]은 이전 내용 그대로 남는다. rename 이 실패하면 [target]을 지우고 한 번 더 시도한다.
 *
 * rename 성공 여부를 돌려준다. [write]가 던진 예외는 그대로 올라간다.
 */
internal fun writeAtomically(target: File, tmp: File, write: (File) -> Unit): Boolean {
    write(tmp)
    if (tmp.renameTo(target)) return true
    target.delete()
    return tmp.renameTo(target)
}
