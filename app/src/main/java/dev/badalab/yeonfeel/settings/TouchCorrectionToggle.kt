package dev.badalab.yeonfeel.settings

import android.app.Activity
import dev.badalab.yeonfeel.R

/**
 * 터치 보정 스위치 처리. 보정은 타점 수집이 재료 — 수집이 꺼진 채 켜면 스위치를 되돌리고
 * 함께 켤지 확인받는다. 확인하면 둘 다 켜고 [onBothEnabled]를 부른다.
 * 그 밖에는 값을 그대로 저장하고 [onApplied]를 부른다.
 */
internal fun Activity.toggleTouchCorrection(
    ui: SettingComponents,
    settings: KeyboardSettings,
    checked: Boolean,
    view: SettingComponents.ToggleView,
    onBothEnabled: () -> Unit,
    onApplied: (Boolean) -> Unit = {},
) {
    if (checked && !settings.touchStatsEnabled) {
        view.isChecked = false
        ui.confirmBottom(
            title = getString(R.string.debug_touch_correction),
            message = getString(R.string.debug_touch_correction_dialog_message),
            confirmLabel = getString(R.string.debug_touch_correction_dialog_confirm),
            cancelLabel = getString(R.string.clipboard_cancel),
        ) {
            settings.touchCorrectionEnabled = true
            settings.touchStatsEnabled = true
            onBothEnabled()
        }
    } else {
        settings.touchCorrectionEnabled = checked
        onApplied(checked)
    }
}
