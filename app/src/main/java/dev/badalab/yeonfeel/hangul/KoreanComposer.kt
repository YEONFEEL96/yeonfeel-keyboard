package dev.badalab.yeonfeel.hangul

/**
 * 한국어 조합기 공통 인터페이스. 두벌식·단모음은 [HangulComposer],
 * 천지인은 [ChunjiinComposer], 나랏글은 [NaratgulComposer]가 구현한다.
 */
interface KoreanComposer {
    val isComposing: Boolean

    /** [now]는 같은 키 연타(멀티탭) 판정용. 연타 개념이 없는 조합기는 무시한다. */
    fun input(jamo: Char, now: Long): HangulComposer.Result

    fun backspace(): HangulComposer.Result?

    fun flush(): String

    fun reset()
}
