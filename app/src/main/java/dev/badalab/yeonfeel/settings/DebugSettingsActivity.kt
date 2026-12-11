package dev.badalab.yeonfeel.settings

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import dev.badalab.yeonfeel.R

/** 실험실: 실험 기능 목록. */
class DebugSettingsActivity : Activity() {

    private lateinit var settings: KeyboardSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = KeyboardSettings(this)
        title = getString(R.string.debug_menu)
    }

    override fun onResume() {
        super.onResume()
        buildUi()
    }

    private fun buildUi() {
        val ui = SettingComponents(this)
        ui.header(getString(R.string.debug_menu))

        ui.card(
            ui.switchNavRow(
                label = getString(R.string.debug_touch_correction),
                subLabel = buildList {
                    if (settings.touchCorrectionBasic) add(getString(R.string.touch_basic))
                    if (settings.touchCorrectionAi) add(getString(R.string.touch_ai))
                }.joinToString(" · ").ifEmpty { null },
                checked = settings.touchCorrectionEnabled,
                onToggle = { checked, view ->
                    toggleTouchCorrection(ui, settings, checked, view, onBothEnabled = ::buildUi)
                },
                onOpen = { startActivity(Intent(this, TouchCorrectionActivity::class.java)) },
            ),
            ui.switchRow(
                getString(R.string.dwaet_fix_title),
                getString(R.string.dwaet_fix_sub),
                settings.dwaetFixEnabled,
            ) { checked, _ -> settings.dwaetFixEnabled = checked },
        )

        ui.show()
    }
}
