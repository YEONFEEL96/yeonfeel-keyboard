package dev.badalab.yeonfeel.translate.mlkit

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 키보드가 보내는 깨우기 신호. 꺼진 애드온으로의 바인드를 거절하는 휴대폰이 있어, 키보드는 이 신호로
 * 애드온 프로세스를 띄운 뒤 번역 서비스에 다시 바인드한다. 프로세스가 뜨는 것 자체가 목적이라 할 일은 없다.
 * 매니페스트에서 번역 서비스와 같은 서명 권한으로 보호한다.
 */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = Unit
}
