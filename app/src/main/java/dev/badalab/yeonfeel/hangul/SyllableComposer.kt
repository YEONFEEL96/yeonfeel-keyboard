package dev.badalab.yeonfeel.hangul

/**
 * 초성과 받침을 같은 방식으로 들고 있는 조합기의 공통 부분: 받침 글자와 도깨비불.
 * 모음과 백스페이스는 조합기마다 저장 방식이 달라 각 조합기에 둔다.
 */
abstract class SyllableComposer : KoreanComposer {
    protected var cho: Char? = null // 초성 (호환 자모)
    protected var jong: String = "" // 받침 키 입력 1~2타 (호환 자모)

    /** 지금 조합 중인 글자. */
    protected abstract fun composed(): String

    protected fun jongChar(): Char? = HangulTables.jongChar(jong)

    /**
     * 도깨비불: 받침의 마지막 자음을 다음 글자의 초성으로 옮긴다. 남은 받침으로 지금 글자를 확정하고
     * [reset]한 뒤, 옮긴 자음을 초성으로 두고 [startVowel]로 새 글자의 모음을 넣는다.
     */
    protected fun moveFinalToNextSyllable(startVowel: () -> Unit): HangulComposer.Result {
        val moving = jong.last()
        jong = jong.dropLast(1)
        val committed = composed()
        reset()
        cho = moving
        startVowel()
        return HangulComposer.Result(committed, composed())
    }
}
