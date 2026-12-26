package nod.client.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.core.net.toUri
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import nod.client.logic.SpeechAccount
import nod.client.logic.SpeechApi
import nod.client.logic.SpeechProvider
import org.json.JSONArray
import org.json.JSONObject

enum class NotificationMode(val wire: String) {
    INSTANT("instant"),
    EVERY_15_MINUTES("every15"),
    OFF("off");

    companion object {
        fun fromWire(value: String?): NotificationMode =
            entries.firstOrNull { it.wire == value } ?: INSTANT
    }
}

enum class NotificationContent(val wire: String) {
    HIDDEN("hidden"),
    TYPE_ONLY("type"),
    FULL_TEXT("full");

    companion object {
        fun fromWire(value: String?): NotificationContent =
            entries.firstOrNull { it.wire == value } ?: HIDDEN
    }
}

enum class ThemeChoice(val wire: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark");

    companion object {
        fun fromWire(value: String?): ThemeChoice = entries.firstOrNull { it.wire == value } ?: SYSTEM
    }
}

/** The colour of the owner's side of the app. Nod's own yellow stays in every one. */
enum class ColorChoice(val wire: String) {
    PINE("pine"),
    OCEAN("ocean"),
    PLUM("plum"),
    BERRY("berry"),
    GRAPHITE("graphite"),

    /** The colours Android takes from the wallpaper. */
    PHONE("phone");

    companion object {
        fun fromWire(value: String?): ColorChoice = entries.firstOrNull { it.wire == value } ?: PINE
    }
}

/** How large the words in a chat are, on top of the phone's own font size. */
enum class ChatTextSize(val wire: String, val scale: Float) {
    SMALLER("smaller", 0.9f),
    NORMAL("normal", 1f),
    LARGER("larger", 1.15f),
    LARGEST("largest", 1.3f);

    companion object {
        fun fromWire(value: String?): ChatTextSize = entries.firstOrNull { it.wire == value } ?: NORMAL
    }
}

/** What the app shows when it opens. */
enum class StartPage(val wire: String) {
    CHATS("chats"),
    NOD("nod");

    companion object {
        fun fromWire(value: String?): StartPage = entries.firstOrNull { it.wire == value } ?: CHATS
    }
}

/** How long the app stays open after the owner last used it (ACT-1). */
enum class LockAfter(val wire: String, val millis: Long) {
    AT_ONCE("now", 0L),
    ONE_MINUTE("1m", 60_000L),
    FIVE_MINUTES("5m", 300_000L),
    FIFTEEN_MINUTES("15m", 900_000L),
    NEVER("never", Long.MAX_VALUE);

    companion object {
        /** A word this version does not know locks the app, as a fresh install does. */
        fun fromWire(value: String?): LockAfter = entries.firstOrNull { it.wire == value } ?: FIVE_MINUTES
    }
}

/** How fast an answer is read aloud and a sound file is played. */
enum class ReadingSpeed(val wire: String, val rate: Float) {
    SLOWEST("0.6", 0.6f),
    SLOW("slow", 0.8f),
    NORMAL("normal", 1f),
    BRISK("1.2", 1.2f),
    FAST("fast", 1.4f),
    FASTER("1.6", 1.6f),
    VERY_FAST("1.8", 1.8f),
    DOUBLE("2", 2f),
    ;

    companion object {
        fun fromWire(value: String?): ReadingSpeed = entries.firstOrNull { it.wire == value } ?: NORMAL
    }
}

data class AppSettings(
    val serverUrl: String = "",
    val token: String = "",
    val notificationMode: NotificationMode = NotificationMode.INSTANT,
    val notificationContent: NotificationContent = NotificationContent.HIDDEN,
    val hostname: String = "phone-0000",
    val tailscalePeerId: String = "",
    val tailscaleTag: Boolean = false,
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    val blockScreenshots: Boolean = true,
    /** The package of the camera app the owner said yes to. */
    val cameraApp: String = "",
    val colors: ColorChoice = ColorChoice.PINE,
    /** Black instead of dark green-grey behind everything in the dark theme. */
    val pureBlack: Boolean = false,
    val chatText: ChatTextSize = ChatTextSize.NORMAL,
    /** What the chat list shows above the chats. */
    val homeAsks: Boolean = true,
    val homeTasks: Boolean = true,
    val homeSchedules: Boolean = false,
    /** The tabs in the bottom bar besides Chats and Settings. */
    val tasksTab: Boolean = true,
    val filesTab: Boolean = true,
    val startPage: StartPage = StartPage.CHATS,
    /** Reply, Approve and Decline buttons on notifications (ACT-6). Each opens a screen that asks again. */
    val notificationActions: Boolean = true,
    val lockAfter: LockAfter = LockAfter.FIVE_MINUTES,
    /** Off: the app takes the place, the time and the camera out of a photo before it goes to Nod (APP-3). */
    val photosUnchanged: Boolean = false,
    /** Keeps the newest messages of every chat on the phone, encrypted, to read without a connection (DAT-9). */
    val keepChats: Boolean = false,
    /** Follow Nod's quiet hours for plain message notifications; approvals and questions always sound. */
    val notificationQuietHours: Boolean = true,
    /** The owner has seen the offer to keep chats on the phone. */
    val keepChatsOffered: Boolean = false,
    /** The speech service that reads answers aloud; empty for the one chosen in the phone's settings. */
    val aloudEngine: String = "",
    /** The voice for each language; empty for the best one there is. */
    val aloudGerman: String = "",
    val aloudEnglish: String = "",
    val aloudSpeed: ReadingSpeed = ReadingSpeed.NORMAL,
    /** On: a service on the internet reads, with the owner's own key. Off: the phone does. */
    val aloudOnline: Boolean = false,
    val aloudProvider: SpeechProvider = SpeechProvider.OPENROUTER,
    val aloudAccounts: Map<SpeechProvider, SpeechAccount> = emptyMap(),
    /** A chat with unread answers opens at the first of them instead of at its end. */
    val unreadFirst: Boolean = true,
    /** Apps that may read notifications and that the owner lets read Nod's words as well: package and signer (ACT-5). */
    val trustedReaders: Set<String> = emptySet(),
) {
    /** The service that reads aloud, as far as the owner set it up. */
    val aloudAccount: SpeechAccount get() = aloudAccounts[aloudProvider] ?: SpeechAccount()

    val serverHost: String? get() = parseServerUrl(serverUrl)?.removePrefix("https://")

    /** Never let the token reach a log or an exception message through toString. */
    override fun toString(): String =
        "AppSettings(serverUrl=$serverUrl, token=<redacted>, notificationMode=$notificationMode, notificationContent=$notificationContent)"

    fun isValid(): Boolean = serverHost != null && token.isNotBlank()
}

private val HOST_PATTERN = Regex("^[a-z0-9-]{1,63}\\.[a-z0-9-]{1,63}\\.ts\\.net$")
private val HOSTNAME_PATTERN = Regex("^[a-z0-9-]{1,63}$")

/**
 * Accepts only https://<node>.<tailnet>.ts.net, with no port, path, query or user info
 * (NET-16), and returns it in the form the Tailscale proxy requires.
 */
fun parseServerUrl(raw: String): String? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    val uri = try {
        text.toUri()
    } catch (_: Exception) {
        return null
    }
    if (!uri.scheme.equals("https", ignoreCase = true)) return null
    if (uri.userInfo != null || uri.port != -1) return null
    if (!uri.query.isNullOrEmpty() || !uri.fragment.isNullOrEmpty()) return null
    val path = uri.path
    if (!path.isNullOrEmpty() && path != "/") return null
    val host = uri.host?.lowercase() ?: return null
    if (!HOST_PATTERN.matches(host)) return null
    return "https://$host"
}

fun validHostname(raw: String?): String {
    val value = raw?.trim()?.lowercase().orEmpty()
    return if (HOSTNAME_PATTERN.matches(value)) value else "phone-" + randomHex(2)
}

const val NOD_APP_TAG = "tag:nod-app"

fun tailscaleTags(tagForNod: Boolean): List<String> =
    if (tagForNod) listOf(NOD_APP_TAG) else emptyList()

fun randomHex(bytes: Int): String {
    val buffer = ByteArray(bytes)
    SecureRandom().nextBytes(buffer)
    return buffer.joinToString("") { "%02x".format(it) }
}

object SettingsCodec {
    private const val VERSION = 2

    fun encode(settings: AppSettings): String = JSONObject()
        .put("version", VERSION)
        .put("serverUrl", settings.serverUrl)
        .put("token", settings.token)
        .put("notificationMode", settings.notificationMode.wire)
        .put("notificationContent", settings.notificationContent.wire)
        .put("trustedReaders", JSONArray(settings.trustedReaders.toList()))
        .put("hostname", settings.hostname)
        .put("tailscalePeerId", settings.tailscalePeerId)
        .put("tailscaleTag", settings.tailscaleTag)
        .put("theme", settings.theme.wire)
        .put("blockScreenshots", settings.blockScreenshots)
        .put("cameraApp", settings.cameraApp)
        .put("colors", settings.colors.wire)
        .put("pureBlack", settings.pureBlack)
        .put("chatText", settings.chatText.wire)
        .put("homeAsks", settings.homeAsks)
        .put("homeTasks", settings.homeTasks)
        .put("homeSchedules", settings.homeSchedules)
        .put("tasksTab", settings.tasksTab)
        .put("notificationActions", settings.notificationActions)
        .put("filesTab", settings.filesTab)
        .put("startPage", settings.startPage.wire)
        .put("lockAfter", settings.lockAfter.wire)
        .put("photosUnchanged", settings.photosUnchanged)
        .put("keepChats", settings.keepChats)
        .put("notificationQuietHours", settings.notificationQuietHours)
        .put("keepChatsOffered", settings.keepChatsOffered)
        .put("aloudEngine", settings.aloudEngine)
        .put("aloudGerman", settings.aloudGerman)
        .put("aloudEnglish", settings.aloudEnglish)
        .put("aloudSpeed", settings.aloudSpeed.wire)
        .put("aloudOnline", settings.aloudOnline)
        .put("aloudProvider", settings.aloudProvider.wire)
        .put("aloudAccounts", encodeAccounts(settings.aloudAccounts))
        .put("unreadFirst", settings.unreadFirst)
        .toString()

    private fun encodeAccounts(accounts: Map<SpeechProvider, SpeechAccount>): JSONObject {
        val all = JSONObject()
        for ((provider, account) in accounts) {
            all.put(
                provider.wire,
                JSONObject()
                    .put("key", account.key)
                    .put("model", account.model)
                    .put("voice", account.voice)
                    .put("address", account.address)
                    .put("format", account.format)
                    .put("maxText", account.maxText),
            )
        }
        return all
    }

    private fun decodeAccounts(all: JSONObject?): Map<SpeechProvider, SpeechAccount> = buildMap {
        for (provider in SpeechProvider.entries) {
            val json = all?.optJSONObject(provider.wire) ?: continue
            put(
                provider,
                SpeechAccount(
                    key = json.optString("key", ""),
                    model = json.optString("model", ""),
                    voice = json.optString("voice", ""),
                    address = json.optString("address", ""),
                    format = json.optString("format", "mp3"),
                    maxText = json.optInt("maxText", SpeechApi.LONGEST_PART).coerceIn(1, SpeechApi.LONGEST_PART),
                ),
            )
        }
    }

    fun decode(text: String): AppSettings? = try {
        val json = JSONObject(text)
        val version = json.optInt("version", 0)
        if (version !in 1..VERSION) null else AppSettings(
            serverUrl = json.optString("serverUrl", ""),
            token = json.optString("token", ""),
            notificationMode = NotificationMode.fromWire(json.optString("notificationMode", "").ifEmpty { null }),
            notificationContent = NotificationContent.fromWire(json.optString("notificationContent", "").ifEmpty { null }),
            trustedReaders = json.optJSONArray("trustedReaders")
                ?.let { list -> (0 until list.length()).mapNotNull { list.optString(it).ifBlank { null } }.toSet() }
                .orEmpty(),
            hostname = validHostname(json.optString("hostname", "").ifEmpty { null }),
            tailscalePeerId = json.optString("tailscalePeerId", ""),
            tailscaleTag = json.optBoolean("tailscaleTag", false),
            theme = ThemeChoice.fromWire(json.optString("theme", "")),
            blockScreenshots = json.optBoolean("blockScreenshots", true),
            cameraApp = json.optString("cameraApp", ""),
            colors = ColorChoice.fromWire(json.optString("colors", "")),
            pureBlack = json.optBoolean("pureBlack", false),
            chatText = ChatTextSize.fromWire(json.optString("chatText", "")),
            homeAsks = json.optBoolean("homeAsks", true),
            homeTasks = json.optBoolean("homeTasks", true),
            homeSchedules = json.optBoolean("homeSchedules", false),
            tasksTab = json.optBoolean("tasksTab", true),
            notificationActions = json.optBoolean("notificationActions", true),
            filesTab = json.optBoolean("filesTab", true),
            startPage = StartPage.fromWire(json.optString("startPage", "")),
            lockAfter = LockAfter.fromWire(json.optString("lockAfter", "")),
            photosUnchanged = json.optBoolean("photosUnchanged", false),
            keepChats = json.optBoolean("keepChats", false),
            notificationQuietHours = json.optBoolean("notificationQuietHours", true),
            keepChatsOffered = json.optBoolean("keepChatsOffered", false),
            aloudEngine = json.optString("aloudEngine", ""),
            aloudGerman = json.optString("aloudGerman", ""),
            aloudEnglish = json.optString("aloudEnglish", ""),
            aloudSpeed = ReadingSpeed.fromWire(json.optString("aloudSpeed", "")),
            aloudOnline = json.optBoolean("aloudOnline", false),
            aloudProvider = SpeechProvider.fromWire(json.optString("aloudProvider", "")) ?: SpeechProvider.OPENROUTER,
            aloudAccounts = decodeAccounts(json.optJSONObject("aloudAccounts")),
            unreadFirst = json.optBoolean("unreadFirst", true),
        )
    } catch (_: Exception) {
        null
    }
}

/** AES-256-GCM keys in Android Keystore; nothing is ever written to a plain file. */
object SecureKeyStore {
    private const val PROVIDER = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    private fun keyStore(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun key(alias: String): SecretKey {
        val store = keyStore()
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun encrypt(alias: String, plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(alias))
        val iv = cipher.iv
        require(iv.size == IV_BYTES) { "unexpected IV size" }
        val ciphertext = cipher.doFinal(plain)
        return byteArrayOf(1, iv.size.toByte()) + iv + ciphertext
    }

    fun decrypt(alias: String, blob: ByteArray): ByteArray {
        require(blob.size > 2 + IV_BYTES) { "truncated ciphertext" }
        require(blob[0].toInt() == 1) { "unsupported format" }
        val ivLen = blob[1].toInt()
        require(ivLen == IV_BYTES) { "unexpected IV size" }
        val iv = blob.copyOfRange(2, 2 + ivLen)
        val ciphertext = blob.copyOfRange(2 + ivLen, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(alias), GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(ciphertext)
    }

    fun eraseKey(alias: String) {
        val store = keyStore()
        if (store.containsAlias(alias)) store.deleteEntry(alias)
    }
}

/** Settings live encrypted in no_backup/secrets/settings.bin under a Keystore key. */
class SettingsStore(private val context: Context) {
    private val alias = "nod-settings"
    private val file: File get() = File(context.noBackupFilesDir, "secrets/settings.bin")

    fun load(): AppSettings? {
        val target = file
        if (!target.isFile) return null
        return try {
            val plain = SecureKeyStore.decrypt(alias, target.readBytes())
            SettingsCodec.decode(plain.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    /** When [load] gives nothing although this is true, the settings could not be read. That is no fresh install. */
    fun exists(): Boolean = file.isFile

    fun save(settings: AppSettings) {
        val dir = file.parentFile ?: return
        if (!dir.exists()) dir.mkdirs()
        val blob = SecureKeyStore.encrypt(alias, SettingsCodec.encode(settings).toByteArray(Charsets.UTF_8))
        val temp = File(dir, "settings.bin.tmp")
        temp.writeBytes(blob)
        if (!temp.renameTo(file)) {
            file.writeBytes(blob)
            temp.delete()
        }
    }

    fun clear() {
        file.delete()
        SecureKeyStore.eraseKey(alias)
    }
}

/** 32-byte Tailscale state key, wrapped by the Keystore key `ts-state` (NET-4). */
object TailscaleKeyStore {
    private const val ALIAS = "ts-state"
    private const val FILE_NAME = "secrets/ts-state.bin"

    fun unwrapOrCreate(context: Context): ByteArray {
        val dir = File(context.noBackupFilesDir, "secrets")
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, FILE_NAME.removePrefix("secrets/"))
        if (file.isFile) {
            return SecureKeyStore.decrypt(ALIAS, file.readBytes()).also {
                require(it.size == 32) { "bad state key size" }
            }
        }
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val blob = SecureKeyStore.encrypt(ALIAS, key)
        val temp = File(dir, "ts-state.bin.tmp")
        temp.writeBytes(blob)
        if (!temp.renameTo(file)) {
            file.writeBytes(blob)
            temp.delete()
        }
        return key
    }
}
