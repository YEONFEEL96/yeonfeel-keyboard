package dev.badalab.yeonfeel.clipboard

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 클립보드 이력의 암호화 영속 저장소.
 *
 * - 키는 Android Keystore에 생성한 AES-256 키 — 하드웨어 보관이 가능한 기기에서는
 *   하드웨어에 격리되며, 어떤 경우에도 키 자체를 추출할 수 없다.
 * - 데이터는 AES-GCM(무결성 인증 포함)으로 암호화해 앱 전용 내부 저장소 파일에 쓴다.
 *   파일을 통째로 가져가도 이 기기의 Keystore 없이는 복호화할 수 없다.
 * - 쓰기는 임시 파일 rename 으로 교체한다. 읽기·복호화·해석에 실패한 파일은 다음 로드에서
 *   다시 읽고, 그 전에 저장해야 하면 [UNREADABLE_SUFFIX] 파일로 옮겨 둔 뒤 쓴다.
 *   옮겨 둔 파일은 로드 때 다시 읽어 보고, 읽히면 지금 파일과 합쳐 저장한 뒤 지운다.
 * - 메서드는 @Synchronized 로 직렬화한다. 로드와 저장은 IME의 io 스레드에서, 초기화는
 *   설정 화면의 다른 인스턴스에서 부른다.
 */
class SecureClipboardStore internal constructor(
    dir: File,
    private val codec: ClipboardCodec,
    private val warn: (String, Throwable?) -> Unit = { message, error -> Log.w(TAG, message, error) },
) {
    constructor(context: Context) : this(context.filesDir, KeystoreClipboardCodec())

    /** 로드 결과. [recovered]면 옮겨 둔 파일에서 되찾은 항목이 섞여 있어 지금 이력과 합쳐야 한다. */
    class Loaded(val entries: List<ClipboardHistory.Entry>, val recovered: Boolean)

    private val file = File(dir, FILE_NAME)
    private val tmpFile = File(dir, "$FILE_NAME.tmp")
    private val unreadableFile = File(dir, FILE_NAME + UNREADABLE_SUFFIX)

    /** 마지막으로 읽거나 쓴 [file]의 mtime. 파일이 없으면 0, 아직 읽지 않았으면 -1. */
    private var loadedMtime = -1L

    /** 이 인스턴스에서 [unreadableFile]을 다시 읽어 봤는지. 읽히지 않는 파일을 매번 복호화하지 않는다. */
    private var unreadableRetried = false

    /**
     * 파일이 마지막 로드 이후 바뀌었을 때만 읽어 돌려준다 (변경 없으면 null).
     * 읽지 못하면 null을 돌려주고 mtime을 기록하지 않아 다음 호출에서 다시 읽는다.
     */
    @Synchronized
    fun loadIfChanged(): Loaded? {
        val mtime = currentMtime()
        var loaded: List<ClipboardHistory.Entry>? = null
        if (mtime != loadedMtime) {
            if (mtime == 0L) {
                loadedMtime = 0L
                loaded = emptyList()
            } else {
                loaded = readMain(mtime) ?: return null
            }
        }
        if (unreadableRetried || !unreadableFile.exists()) {
            return loaded?.let { Loaded(it, recovered = false) }
        }
        unreadableRetried = true
        val recovered = read(unreadableFile)?.entries ?: return loaded?.let { Loaded(it, recovered = false) }
        val current = loaded ?: (if (mtime == 0L) emptyList() else readMain(mtime)) ?: return null
        val merged = ClipboardHistory.mergeEntries(current, recovered)
        if (!save(merged)) {
            // 합친 결과를 쓰지 못했다. 되찾은 항목을 넘기지 않고 다음 로드에서 처음부터 다시 합친다.
            unreadableRetried = false
            return loaded?.let { Loaded(it, recovered = false) }
        }
        unreadableFile.delete()
        return Loaded(merged, recovered = true)
    }

    /**
     * 저장 성공 여부를 돌려준다. 디스크의 파일이 마지막으로 읽거나 쓴 파일이 아니면 덮어쓰지 않고
     * [unreadableFile]로 옮긴다. 옮겨 둔 파일이 이미 있으면 어느 쪽도 지우지 않도록 저장을 포기한다.
     */
    @Synchronized
    fun save(entries: List<ClipboardHistory.Entry>): Boolean {
        val mtime = currentMtime()
        if (mtime != 0L && mtime != loadedMtime) {
            if (unreadableFile.exists() || !file.renameTo(unreadableFile)) {
                warn("읽지 못한 클립보드 파일을 보존하려고 저장하지 않음", null)
                return false
            }
            // 파일이 없는 상태를 이 인스턴스가 만들었다. 아래 쓰기가 실패해도 외부 초기화로 보지 않는다.
            loadedMtime = 0L
            unreadableRetried = false
        }
        return runCatching {
            tmpFile.writeBytes(codec.encode(entries))
            if (!tmpFile.renameTo(file)) {
                file.delete()
                if (!tmpFile.renameTo(file)) error("rename failed")
            }
            // 자기 자신이 쓴 변경을 loadIfChanged 가 되읽지 않도록 mtime 을 맞춘다.
            loadedMtime = file.lastModified()
            true
        }.onFailure { warn("클립보드 암호화 저장 실패", it) }.getOrDefault(false)
    }

    @Synchronized
    fun clear() {
        file.delete()
        tmpFile.delete()
        unreadableFile.delete()
        loadedMtime = -1L
    }

    private fun currentMtime(): Long = if (file.exists()) file.lastModified() else 0L

    /** [file]을 읽는다. 구키로 저장된 파일이면 새 키로 다시 저장한 뒤 구키를 지운다. */
    private fun readMain(mtime: Long): List<ClipboardHistory.Entry>? {
        val decoded = read(file) ?: return null
        loadedMtime = mtime
        if (decoded.legacyKey && save(decoded.entries)) {
            runCatching { codec.dropLegacyKey() }
        }
        return decoded.entries
    }

    private fun read(source: File): ClipboardCodec.Decoded? {
        val bytes = runCatching { source.readBytes() }.getOrNull()
        val decoded = bytes?.let { codec.decode(it) }
        if (decoded == null) warn("클립보드 파일을 읽지 못함 — 파일 보존: ${source.name}", null)
        return decoded
    }

    companion object {
        private const val TAG = "SecureClipboard"
        internal const val FILE_NAME = "clipboard.bin"
        internal const val UNREADABLE_SUFFIX = ".unreadable"
    }
}

/** 클립보드 이력과 파일 바이트 사이의 변환. 읽을 수 없는 바이트는 [decode]가 null을 돌려준다. */
internal interface ClipboardCodec {
    class Decoded(val entries: List<ClipboardHistory.Entry>, val legacyKey: Boolean)

    fun encode(entries: List<ClipboardHistory.Entry>): ByteArray

    fun decode(bytes: ByteArray): Decoded?

    fun dropLegacyKey()
}

/** Keystore AES-GCM 키로 암호화한 JSON 배열. */
internal class KeystoreClipboardCodec : ClipboardCodec {

    override fun encode(entries: List<ClipboardHistory.Entry>): ByteArray {
        val json = JSONArray()
        entries.forEach { entry ->
            json.put(
                JSONObject()
                    .put(KEY_TEXT, entry.text)
                    .put(KEY_ADDED_AT, entry.addedAt)
                    .put(KEY_PINNED, entry.pinned),
            )
        }
        val plain = json.toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plain)
        return cipher.iv + encrypted
    }

    override fun decode(bytes: ByteArray): ClipboardCodec.Decoded? {
        decrypt(bytes, existingKey(KEY_ALIAS))?.let { json ->
            return parse(json)?.let { ClipboardCodec.Decoded(it, legacyKey = false) }
        }
        // 구버전(비-StrongBox) 키로 저장된 파일이면 새 키로 다시 저장하도록 알린다.
        decrypt(bytes, existingKey(KEY_ALIAS_LEGACY))?.let { json ->
            return parse(json)?.let { ClipboardCodec.Decoded(it, legacyKey = true) }
        }
        return null
    }

    override fun dropLegacyKey() {
        keyStore().deleteEntry(KEY_ALIAS_LEGACY)
    }

    private fun decrypt(bytes: ByteArray, key: SecretKey?): String? {
        if (key == null || bytes.size <= IV_LENGTH) return null
        return runCatching {
            val iv = bytes.copyOfRange(0, IV_LENGTH)
            val encrypted = bytes.copyOfRange(IV_LENGTH, bytes.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun parse(json: String): List<ClipboardHistory.Entry>? = runCatching {
        val array = JSONArray(json)
        buildList {
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                add(
                    ClipboardHistory.Entry(
                        obj.getString(KEY_TEXT),
                        obj.getLong(KEY_ADDED_AT),
                        obj.optBoolean(KEY_PINNED, false),
                    ),
                )
            }
        }
    }.getOrNull()

    private fun keyStore(): KeyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    private fun existingKey(alias: String): SecretKey? =
        runCatching { keyStore().getKey(alias, null) as? SecretKey }.getOrNull()

    /**
     * 새 키는 StrongBox(전용 보안 칩)에 우선 생성하고, 미지원 기기는 TEE로 폴백한다.
     * 어느 쪽이든 키는 하드웨어 밖으로 추출할 수 없다.
     */
    private fun getOrCreateKey(): SecretKey {
        // alias 가 이미 있으면 그 키로만 기존 파일을 복호화할 수 있다. 조회가 실패하면
        // 재생성(=키 교체=데이터 소실)하지 않고 예외를 올려 save 가 이번 저장을 포기하게 한다.
        val store = keyStore()
        if (store.containsAlias(KEY_ALIAS)) {
            return store.getKey(KEY_ALIAS, null) as? SecretKey
                ?: error("clipboard key alias present but not a SecretKey")
        }

        fun spec(strongBox: Boolean): KeyGenParameterSpec {
            val builder = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
            if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                builder.setIsStrongBoxBacked(true)
            }
            return builder.build()
        }

        fun generate(spec: KeyGenParameterSpec): SecretKey {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
            generator.init(spec)
            return generator.generateKey()
        }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                generate(spec(strongBox = true))
            } catch (e: android.security.keystore.StrongBoxUnavailableException) {
                generate(spec(strongBox = false))
            } catch (e: java.security.ProviderException) {
                // 일부 기기는 StrongBox 부재를 ProviderException 으로 던진다.
                generate(spec(strongBox = false))
            }
        } else {
            generate(spec(strongBox = false))
        }
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS_LEGACY = "clipboard_history_key"
        const val KEY_ALIAS = "clipboard_history_key_v2"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_LENGTH = 12
        const val GCM_TAG_BITS = 128
        const val KEY_TEXT = "t"
        const val KEY_ADDED_AT = "a"
        const val KEY_PINNED = "p"
    }
}
