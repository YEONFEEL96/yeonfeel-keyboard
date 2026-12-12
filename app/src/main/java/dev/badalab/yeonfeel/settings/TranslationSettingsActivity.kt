package dev.badalab.yeonfeel.settings

import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.view.View
import android.view.translation.TranslationManager
import androidx.annotation.RequiresApi
import dev.badalab.yeonfeel.R
import dev.badalab.yeonfeel.translate.AddonTranslationBackend
import dev.badalab.yeonfeel.translate.Availability
import dev.badalab.yeonfeel.translate.GeminiBlockFlag
import dev.badalab.yeonfeel.translate.TranslationBackend
import dev.badalab.yeonfeel.translate.TranslationEngine
import dev.badalab.yeonfeel.translate.TranslationLanguage
import dev.badalab.yeonfeel.translate.TranslationResult
import dev.badalab.yeonfeel.translate.protocol.TranslateProtocol

/**
 * 번역 설정: 엔진·언어 선택, 엔진별 사용 가능 상태, 번역 테스트(모델 다운로드 겸), 시스템 번역 언어 팩.
 *
 * 설정 화면은 화면 맨 앞 앱이라 여기서는 어떤 네트워크로든 ML Kit·Gemini Nano 모델을 받는다.
 * 엔진 상태 확인은 조회만 하고 다운로드는 시작하지 않는다 — 다운로드는 사용자가 테스트를 눌렀을 때만.
 */
class TranslationSettingsActivity : Activity() {

    private lateinit var settings: KeyboardSettings
    private lateinit var geminiBlock: GeminiBlockFlag
    private val handler = Handler(Looper.getMainLooper())

    /** 엔진별 상태 확인 결과. 확인 중이면 없다. */
    private val availability = mutableMapOf<TranslationEngine, Availability>()

    /** 상태 확인에 쓰는 엔진들. 확인 결과가 오면(또는 화면을 떠나면) 닫는다. */
    private val checkBackends = mutableListOf<TranslationBackend>()

    /** 결과를 전한 뒤 닫기로 한 엔진들. 닫기 전에 화면이 없어져도 [onDestroy]에서 닫는다. */
    private val closing = mutableListOf<TranslationBackend>()

    /** 한 번 그리는 동안 쓰는 애드온 설치 여부·Gemini 차단 기록 (둘 다 PackageManager 조회). */
    private var addonInstalled = false
    private var geminiBlocked = false

    /** 낡은 확인 결과를 버리기 위한 세대 번호 — 엔진·언어가 바뀌면 새로 확인한다. */
    private var checkGeneration = 0

    /** 진행 중인 번역 테스트의 엔진. 없으면 테스트 중이 아니다. */
    private var testBackend: TranslationBackend? = null
    private var testDeadline = 0L

    /** 테스트 행 아래에 보여줄 결과·진행 상태. null이면 안내 문구. */
    private var testMessage: String? = null

    /** 화면이 앞에 있는지. 떠나 있는 동안에는 상태 확인을 하지 않는다 (돌아오면 다시 확인). */
    private var resumed = false

    /** 시스템 번역 언어 팩 화면을 열 수 있는지. 번역 시스템 서비스가 없는 휴대폰도 있어 화면에 돌아올 때마다 확인한다. */
    private var systemPacksAvailable = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = KeyboardSettings(this)
        geminiBlock = GeminiBlockFlag(this, settings)
        title = getString(R.string.translate_menu)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        systemPacksAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && systemLanguagePacksIntent() != null
        // 시스템 설정에서 언어 팩을 받았거나 애드온을 설치하고 돌아왔을 수 있다 — 다시 확인한다.
        checkAvailability()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        cancelChecks()
        // Gemini Nano는 화면 맨 앞 앱에서만 돌므로 떠난 뒤의 재시도는 막힐 뿐이다. 모델은 AICore가 계속 받는다.
        if (testBackend != null) {
            cancelTest()
            testMessage = null
            buildUi()
        }
    }

    override fun onDestroy() {
        cancelTest()
        cancelChecks()
        handler.removeCallbacksAndMessages(null)
        closing.forEach { it.close() }
        closing.clear()
        super.onDestroy()
    }

    private fun buildUi() {
        val ui = SettingComponents(this)
        ui.header(getString(R.string.translate_menu))

        val selected = settings.translationEngine
        addonInstalled = isAddonInstalled()
        geminiBlocked = geminiBlock.isBlocked()
        val addonMissing = engineStatus(TranslationEngine.MLKIT) == EngineStatus.ADDON_NOT_INSTALLED

        ui.caption(getString(R.string.translate_engine_caption))
        val radios = linkedMapOf<TranslationEngine, View>()
        TranslationEngine.entries.forEach { engine ->
            // 애드온이 없으면 ML Kit 행 오른쪽 끝의 아이콘으로 받는다.
            val download = if (engine == TranslationEngine.MLKIT && addonMissing) {
                ui.trailingIcon(R.drawable.ic_icon_download, getString(R.string.translate_addon_download)) {
                    confirmAddonDownload(ui)
                }
            } else {
                null
            }
            radios[engine] = ui.radioRow(engineTitle(engine), engine == selected, download, getString(engineDescRes(engine)))
        }
        ui.bindRadioGroup(radios) { engine ->
            if (settings.translationEngine == engine) return@bindRadioGroup
            settings.translationEngine = engine
            cancelTest()
            testMessage = null
            buildUi()
        }
        // 이 휴대폰에 없는 엔진은 흐리게 두고 고를 수 없게 한다.
        radios.forEach { (engine, row) ->
            if (engineStatus(engine) == EngineStatus.NOT_ON_THIS_PHONE) {
                SettingComponents.setSectionsEnabled(listOf(row), enabled = false, animate = false)
            }
        }
        val engineRows = radios.values.toMutableList()
        // 애드온이 꺼져 있고 키보드가 깨우지 못했다 — 지금 여는 방법과 계속 깨울 수 있게 하는 방법.
        if (selected == TranslationEngine.MLKIT && engineStatus(TranslationEngine.MLKIT) == EngineStatus.ADDON_NOT_RUNNING) {
            engineRows += ui.textRow(getString(R.string.translate_addon_open), getString(R.string.translate_addon_open_desc)) {
                openAddon()
            }
            engineRows += ui.textRow(
                getString(R.string.translate_addon_autostart),
                getString(R.string.translate_addon_autostart_desc),
            ) { openAddonAutoStartSettings() }
        }
        if (geminiBlocked) {
            engineRows += ui.textRow(
                getString(R.string.translate_gemini_retry),
                getString(R.string.translate_gemini_retry_desc),
            ) {
                geminiBlock.clear()
                buildUi()
            }
        }
        ui.card(*engineRows.toTypedArray())

        ui.caption(getString(R.string.translate_languages_caption))
        ui.card(
            ui.textRow(getString(R.string.translate_source), settings.translationSource.displayName()) {
                pickLanguage(pickSource = true)
            },
            ui.textRow(getString(R.string.translate_target), settings.translationTarget.displayName()) {
                pickLanguage(pickSource = false)
            },
        )

        val testRows = mutableListOf(
            ui.textRow(getString(R.string.translate_test), testMessage ?: getString(R.string.translate_test_hint)) {
                startTest()
            },
        )
        if (systemPacksAvailable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            testRows += ui.textRow(getString(R.string.translate_system_settings)) { openSystemLanguagePacks() }
        }
        ui.card(*testRows.toTypedArray())

        if (selected == TranslationEngine.GEMINI_NANO) ui.caption(getString(R.string.translate_test_gemini_note))
        ui.caption(getString(R.string.translate_privacy_note))

        ui.show()
    }

    /** "엔진 이름 [상태 태그]". 설명은 행이 제목 아래에 따로 붙인다. */
    private fun engineTitle(engine: TranslationEngine): CharSequence {
        val text = SpannableStringBuilder(engineName(this, engine))
        val status = engineStatus(engine)
        // 애드온이 없을 때는 행 오른쪽의 다운로드 아이콘이 알리므로 태그를 두지 않는다.
        if (status != EngineStatus.ADDON_NOT_INSTALLED) {
            val tagStart = text.length
            text.append(getString(statusRes(status)))
            val tag = TagSpan(SettingComponents.SUB_TEXT, SettingComponents.DIVIDER_STRONG, resources.displayMetrics.density)
            text.setSpan(tag, tagStart, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return text
    }

    private fun engineStatus(engine: TranslationEngine): EngineStatus = engineStatus(
        engine = engine,
        availability = availability[engine],
        addonInstalled = addonInstalled,
        geminiBlocked = geminiBlocked,
    )

    /** 애드온 APK를 브라우저로 받는다. 받은 뒤 설치는 Android 설치 화면이 맡는다. */
    private fun confirmAddonDownload(ui: SettingComponents) {
        ui.confirmBottom(
            title = getString(R.string.translate_addon_dialog_title),
            message = getString(R.string.translate_addon_dialog_message),
            confirmLabel = getString(R.string.translate_addon_dialog_confirm),
            cancelLabel = getString(R.string.clipboard_cancel),
        ) { openUrl(getString(R.string.addon_download_url)) }
    }

    /** 애드온 앱을 연다. 열면 애드온 프로세스가 떠서, 휴대폰이 다시 끌 때까지 키보드가 바인드할 수 있다. */
    private fun openAddon() {
        val launch = packageManager.getLaunchIntentForPackage(TranslateProtocol.ADDON_PACKAGE) ?: return
        runCatching { startActivity(launch) }
    }

    /**
     * 애드온의 자동 시작을 허용하는 화면을 연다. 이 화면은 제조사마다 달라 알려진 화면부터 시도하고,
     * 없으면 애드온의 앱 정보 화면을 연다. 다른 앱의 화면이라 없거나 막혀 있을 수 있다.
     */
    private fun openAddonAutoStartSettings() {
        val appInfo = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            android.net.Uri.fromParts("package", TranslateProtocol.ADDON_PACKAGE, null),
        )
        (AUTO_START_SCREENS.map { Intent(it) } + appInfo).firstOrNull { runCatching { startActivity(it) }.isSuccess }
    }

    /** 애드온이 설치돼 있고 키보드와 같은 키로 서명됐는지. 이름만 같은 앱은 설치되지 않은 것으로 본다. */
    private fun isAddonInstalled(): Boolean = AddonTranslationBackend.isTrustedAddonInstalled(this)

    /** 모든 엔진의 상태를 새로 확인한다. 조회만 하고 다운로드는 시작하지 않는다. */
    private fun checkAvailability() {
        cancelChecks()
        availability.clear()
        val generation = ++checkGeneration
        val source = settings.translationSource
        val target = settings.translationTarget
        TranslationEngine.entries.forEach { engine ->
            val backend = TranslationBackend.create(applicationContext, engine, allowMeteredDownload = false)
            checkBackends += backend
            backend.checkAvailability(source, target) { result ->
                checkBackends.remove(backend)
                closeLater(backend)
                if (generation != checkGeneration) return@checkAvailability
                availability[engine] = result
                buildUi()
            }
        }
        buildUi()
    }

    /** 콜백 안에서 바로 닫지 않는다 — 엔진이 콜백을 부른 뒤 할 정리가 남아 있을 수 있다. */
    private fun closeLater(backend: TranslationBackend) {
        closing += backend
        handler.post {
            if (closing.remove(backend)) backend.close()
        }
    }

    private fun cancelChecks() {
        checkGeneration++
        checkBackends.forEach { it.close() }
        checkBackends.clear()
    }

    private fun pickLanguage(pickSource: Boolean) {
        val languages = TranslationLanguage.entries
        val current = if (pickSource) settings.translationSource else settings.translationTarget
        AlertDialog.Builder(this)
            .setTitle(if (pickSource) R.string.translate_source else R.string.translate_target)
            .setSingleChoiceItems(
                languages.map { it.displayName() }.toTypedArray(),
                languages.indexOf(current),
            ) { dialog, which ->
                dialog.dismiss()
                val (source, target) = pickLanguagePair(
                    settings.translationSource,
                    settings.translationTarget,
                    pickSource,
                    languages[which],
                )
                if (source == settings.translationSource && target == settings.translationTarget) {
                    return@setSingleChoiceItems
                }
                settings.translationSource = source
                settings.translationTarget = target
                cancelTest()
                testMessage = null
                // 시스템 번역의 상태는 언어 쌍마다 다르다.
                checkAvailability()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 선택한 엔진으로 원문 언어의 예문을 번역한다. 엔진은 어떤 네트워크에서든 모델을 받을 수 있게 만들고,
     * 결과가 "내려받는 중"이면 [TEST_DOWNLOAD_WAIT_MS]까지 [TEST_RETRY_MS] 간격으로 다시 시도한다.
     */
    private fun startTest() {
        cancelTest()
        val engine = settings.translationEngine
        val source = settings.translationSource
        val target = settings.translationTarget
        val backend = TranslationBackend.create(applicationContext, engine, allowMeteredDownload = true)
        testBackend = backend
        testDeadline = SystemClock.uptimeMillis() + TEST_DOWNLOAD_WAIT_MS
        testMessage = getString(R.string.translate_status_working)
        buildUi()
        attemptTest(backend, engine, source, target)
    }

    private fun attemptTest(
        backend: TranslationBackend,
        engine: TranslationEngine,
        source: TranslationLanguage,
        target: TranslationLanguage,
    ) {
        backend.translate(source.sample, source, target) { result ->
            if (testBackend !== backend) return@translate
            val downloading = result is TranslationResult.Failure &&
                result.reason == TranslationResult.Reason.DOWNLOADING
            if (downloading && SystemClock.uptimeMillis() < testDeadline) {
                testMessage = getString(R.string.translate_status_downloading)
                buildUi()
                handler.postDelayed(
                    { if (testBackend === backend) attemptTest(backend, engine, source, target) },
                    TEST_RETRY_MS,
                )
                return@translate
            }
            testBackend = null
            closeLater(backend)
            testMessage = testResultText(engine, result)
            // 테스트가 모델을 받았을 수 있다 — 상태를 다시 확인한다.
            if (resumed) checkAvailability() else buildUi()
        }
    }

    private fun cancelTest() {
        testBackend?.close()
        testBackend = null
    }

    private fun testResultText(engine: TranslationEngine, result: TranslationResult): String {
        val reason = when (result) {
            is TranslationResult.Success -> return result.text
            is TranslationResult.Failure -> result.reason
        }
        if (reason == TranslationResult.Reason.ENGINE_UNAVAILABLE) {
            return getString(R.string.translate_status_unavailable, engineName(this, engine))
        }
        return getString(
            when (reason) {
                TranslationResult.Reason.LANGUAGE_UNSUPPORTED -> R.string.translate_status_unsupported_pair
                TranslationResult.Reason.NEEDS_DOWNLOAD -> R.string.translate_test_needs_download
                // 시간이 다 되도록 받는 중 — 설정 화면에서는 어떤 네트워크든 허용하므로 Wi-Fi 대기도 같은 뜻.
                TranslationResult.Reason.NEEDS_WIFI,
                TranslationResult.Reason.DOWNLOADING,
                -> R.string.translate_test_still_downloading
                TranslationResult.Reason.BLOCKED_IN_BACKGROUND -> R.string.translate_status_blocked
                TranslationResult.Reason.ADDON_NOT_INSTALLED -> R.string.translate_settings_addon_missing
                TranslationResult.Reason.ADDON_NOT_RUNNING -> R.string.translate_settings_addon_not_running
                TranslationResult.Reason.BUSY -> R.string.translate_status_busy
                TranslationResult.Reason.TEXT_TOO_LONG -> R.string.translate_status_too_long
                TranslationResult.Reason.ENGINE_UNAVAILABLE,
                TranslationResult.Reason.CANCELLED,
                TranslationResult.Reason.ERROR,
                -> R.string.translate_status_error
            },
        )
    }

    /** 시스템 번역 언어 팩 화면을 여는 PendingIntent. 번역 시스템 서비스가 없는 휴대폰에서는 null. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun systemLanguagePacksIntent(): PendingIntent? = runCatching {
        getSystemService(TranslationManager::class.java)?.onDeviceTranslationSettingsActivityIntent
    }.getOrNull()

    /** 시스템 번역 언어 팩 화면. 시스템이 만든 PendingIntent라 화면 맨 앞인 이 앱이 대신 띄운다. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun openSystemLanguagePacks() {
        runCatching {
            val pending = systemLanguagePacksIntent() ?: return
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                options.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE,
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                @Suppress("DEPRECATION")
                options.setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                )
            }
            pending.send(this, 0, null, null, null, null, options.toBundle())
        }
    }

    private fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
        // 브라우저가 하나도 없는 기기에서도 크래시하지 않도록 방어한다.
        runCatching { startActivity(intent) }
    }

    companion object {
        /** 테스트가 모델 다운로드를 기다리는 최대 시간. */
        private const val TEST_DOWNLOAD_WAIT_MS = 120_000L
        private const val TEST_RETRY_MS = 3_000L

        /**
         * 제조사의 자동 시작 관리 화면. 휴대폰이 꺼진 애드온을 막을 때 여기서 애드온을 허용하면 키보드가 깨울 수 있다.
         * vivo에서 확인했다.
         */
        private val AUTO_START_SCREENS = listOf("com.iqoo.secure.BGSTARTUPMANAGER")

        /** 설정 목록 등에 보여줄 엔진 이름. */
        fun engineName(context: Context, engine: TranslationEngine): String = context.getString(
            when (engine) {
                TranslationEngine.SYSTEM -> R.string.translate_engine_system
                TranslationEngine.MLKIT -> R.string.translate_engine_mlkit
                TranslationEngine.GEMINI_NANO -> R.string.translate_engine_gemini
            },
        )

        private fun engineDescRes(engine: TranslationEngine): Int = when (engine) {
            TranslationEngine.SYSTEM -> R.string.translate_engine_system_desc
            TranslationEngine.MLKIT -> R.string.translate_engine_mlkit_desc
            TranslationEngine.GEMINI_NANO -> R.string.translate_engine_gemini_desc
        }

        private fun statusRes(status: EngineStatus): Int = when (status) {
            EngineStatus.CHECKING -> R.string.translate_availability_checking
            EngineStatus.READY -> R.string.translate_availability_ready
            EngineStatus.NEEDS_DOWNLOAD -> R.string.translate_availability_needs_download
            EngineStatus.DOWNLOADING -> R.string.translate_availability_downloading
            EngineStatus.LANGUAGE_UNSUPPORTED -> R.string.translate_availability_unsupported
            EngineStatus.NOT_ON_THIS_PHONE -> R.string.translate_availability_unavailable
            EngineStatus.ADDON_NOT_INSTALLED -> R.string.translate_availability_addon_missing
            EngineStatus.ADDON_NOT_RUNNING -> R.string.translate_availability_not_running
            EngineStatus.BLOCKED_IN_KEYBOARD -> R.string.translate_availability_blocked
            EngineStatus.UNKNOWN -> R.string.translate_availability_unknown
        }
    }
}

/** 설정 화면에 보여주는 엔진 상태. 엔진의 [Availability]에 애드온 설치 여부·키보드 안 차단 기록을 더한다. */
internal enum class EngineStatus {
    CHECKING,
    READY,
    NEEDS_DOWNLOAD,
    DOWNLOADING,
    LANGUAGE_UNSUPPORTED,
    NOT_ON_THIS_PHONE,
    ADDON_NOT_INSTALLED,
    ADDON_NOT_RUNNING,
    BLOCKED_IN_KEYBOARD,
    UNKNOWN,
}

/**
 * 엔진 상태를 정한다. [availability]가 null이면 아직 확인 중.
 *
 * - ML Kit은 애드온 앱이 없으면 확인 결과와 상관없이 [EngineStatus.ADDON_NOT_INSTALLED].
 * - Gemini Nano는 checkStatus()가 AVAILABLE이어도 키보드 안에서는 막힐 수 있다 — 차단 기록이 있으면
 *   기기에 없다는 경우만 빼고 [EngineStatus.BLOCKED_IN_KEYBOARD].
 */
internal fun engineStatus(
    engine: TranslationEngine,
    availability: Availability?,
    addonInstalled: Boolean,
    geminiBlocked: Boolean,
): EngineStatus {
    if (engine == TranslationEngine.MLKIT && !addonInstalled) return EngineStatus.ADDON_NOT_INSTALLED
    if (engine == TranslationEngine.GEMINI_NANO && geminiBlocked && availability != Availability.UNAVAILABLE) {
        return EngineStatus.BLOCKED_IN_KEYBOARD
    }
    return when (availability) {
        null -> EngineStatus.CHECKING
        Availability.READY -> EngineStatus.READY
        Availability.NEEDS_DOWNLOAD -> EngineStatus.NEEDS_DOWNLOAD
        Availability.DOWNLOADING -> EngineStatus.DOWNLOADING
        Availability.LANGUAGE_UNSUPPORTED -> EngineStatus.LANGUAGE_UNSUPPORTED
        Availability.UNAVAILABLE -> EngineStatus.NOT_ON_THIS_PHONE
        Availability.ADDON_NOT_RUNNING -> EngineStatus.ADDON_NOT_RUNNING
        Availability.UNKNOWN -> EngineStatus.UNKNOWN
    }
}

/**
 * 한쪽 언어를 [picked]로 바꾼 새 (원문, 번역) 쌍. 반대쪽과 같은 언어를 고르면 두 언어를 맞바꾼다 —
 * 같은 언어끼리는 번역할 게 없으므로.
 */
internal fun pickLanguagePair(
    source: TranslationLanguage,
    target: TranslationLanguage,
    pickSource: Boolean,
    picked: TranslationLanguage,
): Pair<TranslationLanguage, TranslationLanguage> = if (pickSource) {
    if (picked == target) picked to source else picked to target
} else {
    if (picked == source) target to picked else source to picked
}
