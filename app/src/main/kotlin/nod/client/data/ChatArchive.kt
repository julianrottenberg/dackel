package nod.client.data

import android.app.KeyguardManager
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import nod.client.logic.SafeJson
import nod.client.model.AppState
import nod.client.model.MessagePage
import nod.client.model.ModelParser
import org.json.JSONArray
import org.json.JSONObject

/** The last live answer that can be shown before a new connection works. */
data class StoredChats(
    val savedAt: String,
    val state: AppState,
    val pages: Map<String, MessagePage>,
    /** The clear these chats had last, "" for none. Null in an archive from before the app kept it. */
    val clearedAt: String? = null,
)

private class ArchiveLockedException : Exception()

/** Server JSON worth keeping, sealed under one random key and tied to each file's own name. */
class ChatArchive internal constructor(
    private val directory: File,
    private val wrapKey: (ByteArray) -> ByteArray,
    private val unwrapKey: (ByteArray) -> ByteArray,
    private val eraseKey: () -> Unit,
    private val isLocked: () -> Boolean,
    private val now: () -> Instant,
) {
    constructor(context: Context) : this(
        directory = File(context.noBackupFilesDir, "chat-archive"),
        wrapKey = { ChatArchiveKeys.seal(it) },
        unwrapKey = { ChatArchiveKeys.open(it) },
        eraseKey = { ChatArchiveKeys.erase() },
        isLocked = { context.getSystemService(KeyguardManager::class.java).isDeviceLocked },
        now = Instant::now,
    )

    private val stateFile get() = File(directory, "state.bin")
    private val keyFile get() = File(directory, "data-key.bin")
    private val mainFile get() = File(directory, "main.bin")
    private val inputHashes = HashMap<String, String>()
    private val newestAnswers = HashMap<String, String>()
    private var cachedThread: String? = null
    private var cachedBots = emptySet<String>()
    private var cachedSavedAt: Instant? = null
    private var primed = false

    @Synchronized
    fun save(state: JSONObject, pages: Map<String, JSONArray> = emptyMap()) {
        val clean = withoutOldPreviews(cleanState(state))
        val stateHash = hash(clean)
        val mainInput = cleanArray(state.optJSONArray("messages"))
        val mainHash = hash(mainInput)
        val helperInputs = pages.mapValues { cleanArray(it.value) }
        val botIds = botIds(clean)
        if (primed && !timeIsOld() && stateHash == inputHashes[stateFile.name] && mainHash == inputHashes[mainFile.name] &&
            cachedThread == clean.optString("threadId") && cachedBots == botIds &&
            helperInputs.all { (key, value) -> inputHashes[key] == hash(value) }
        ) return

        directory.mkdirs()
        val key = keyForWrite()
        prime(key)
        val threadChanged = cachedThread != null && cachedThread != clean.optString("threadId")
        val stateChanged = timeIsOld() || stateHash != inputHashes[stateFile.name] || threadChanged || cachedBots != botIds
        val oldMain = if (!threadChanged && mainHash != inputHashes[mainFile.name]) {
            readMessages(mainFile, key) ?: JSONArray()
        } else {
            JSONArray()
        }
        val main = if (threadChanged || mainHash != inputHashes[mainFile.name]) {
            merged(oldMain, mainInput)
        } else {
            oldMain
        }
        val mainChanged = threadChanged || main.toString() != oldMain.toString()
        val helpers = HashMap<String, Pair<JSONArray, JSONArray>>()
        for ((chatKey, input) in helperInputs) {
            if (inputHashes[chatKey] == hash(input)) continue
            val botId = chatKey.removePrefix("bot:")
            if (botId !in botIds) continue
            val before = readMessages(botFile(botId), key) ?: JSONArray()
            helpers[botId] = before to merged(before, input)
        }
        val stale = cachedBots - botIds
        val changed = stateChanged || mainChanged || stale.isNotEmpty() || helpers.any { it.value.first.toString() != it.value.second.toString() }
        if (!changed) {
            inputHashes[stateFile.name] = stateHash
            inputHashes[mainFile.name] = mainHash
            helperInputs.forEach { (chatKey, input) -> inputHashes[chatKey] = hash(input) }
            return
        }
        val savedAt = now()
        writeJson(stateFile, JSONObject().put("version", VERSION).put("savedAt", savedAt.toString()).put("state", clean), key)
        cachedSavedAt = savedAt
        if (mainChanged) writeJson(mainFile, main, key)
        for ((botId, pair) in helpers) {
            if (pair.first.toString() != pair.second.toString()) writeJson(botFile(botId), pair.second, key)
            newestAnswers[botId] = newestAnswer(pair.second).orEmpty()
        }
        stale.forEach {
            botFile(it).delete()
            newestAnswers.remove(it)
            inputHashes.remove(DraftStore.chatKey(it))
        }
        inputHashes[stateFile.name] = stateHash
        inputHashes[mainFile.name] = mainHash
        helperInputs.forEach { (chatKey, input) -> inputHashes[chatKey] = hash(input) }
        cachedThread = clean.optString("threadId")
        cachedBots = botIds
    }

    @Synchronized
    fun load(): StoredChats? = try {
        readStored()
    } catch (_: ArchiveLockedException) {
        null
    } catch (_: Exception) {
        if (!isLocked()) delete()
        null
    }

    /** Without its state or its main chat the rest goes too. An empty chat with a time on it would look like a whole one. */
    private fun readStored(): StoredChats? {
        if (!stateFile.isFile || isLocked()) return null
        if (!keyFile.isFile) return unreadable()
        val key = keyForRead() ?: return null
        val root = readObject(stateFile, key) ?: return unreadable()
        val stored = root.optJSONObject("state")
        if (root.optInt("version") != VERSION || stored == null) return unreadable()
        val clean = withoutOldPreviews(stored)
        if (clean.toString() != stored.toString()) writeJson(stateFile, root.put("state", clean), key)
        val hadMain = mainFile.isFile
        val main = readMessages(mainFile, key) ?: if (hadMain) return unreadable() else JSONArray()
        val stateJson = JSONObject(clean.toString()).put("messages", main)
        resetCaches()
        cachedThread = clean.optString("threadId")
        cachedBots = botIds(clean)
        cachedSavedAt = parseTime(root.optString("savedAt"))
        inputHashes[stateFile.name] = hash(clean)
        primed = true
        val pages = HashMap<String, MessagePage>()
        val bots = clean.optJSONArray("bots") ?: JSONArray()
        for (index in 0 until bots.length()) {
            val botId = bots.optJSONObject(index)?.optString("id").orEmpty()
            if (botId.isBlank()) continue
            val messages = readMessages(botFile(botId), key) ?: continue
            newestAnswer(messages)?.let { newestAnswers[botId] = it }
            pages[DraftStore.chatKey(botId)] = MessagePage(ModelParser.parseMessages(messages), hasMore = false)
        }
        return StoredChats(
            savedAt = root.optString("savedAt"),
            state = ModelParser.parseState(stateJson),
            pages = pages,
            clearedAt = if (clean.has(CLEARED)) clean.optString(CLEARED) else null,
        )
    }

    private fun unreadable(): StoredChats? {
        delete()
        return null
    }

    /** Newest stored assistant answer, read from disk only when this instance has not looked yet. */
    @Synchronized
    fun newestAnswerAt(botId: String): String? {
        if (primed) return newestAnswers[botId]
        if (!stateFile.isFile || isLocked()) return null
        val key = keyForRead() ?: return null
        prime(key)
        return newestAnswers[botId]
    }

    @Synchronized
    fun clearMain() {
        mainFile.delete()
        File(directory, mainFile.name + ".tmp").delete()
        resetCaches()
    }

    /** Without the wrapped key, a partially deleted directory is still unreadable. */
    @Synchronized
    fun delete() {
        keyFile.delete()
        File(directory, keyFile.name + ".tmp").delete()
        resetCaches()
        directory.deleteRecursively()
        runCatching { eraseKey() }
    }

    private fun resetCaches() {
        inputHashes.clear()
        newestAnswers.clear()
        cachedThread = null
        cachedBots = emptySet()
        cachedSavedAt = null
        primed = false
    }

    /** "As of" on the screen means the last contact with Nod, so it moves on when nothing else changed too. */
    private fun timeIsOld(): Boolean = cachedSavedAt?.let { now().isAfter(it.plusSeconds(TIME_STEP_SECONDS)) } == true

    private fun prime(key: ByteArray) {
        if (primed) return
        val root = readObject(stateFile, key)
        val clean = root?.optJSONObject("state")
        cachedSavedAt = root?.let { parseTime(it.optString("savedAt")) }
        cachedThread = clean?.optString("threadId")
        cachedBots = clean?.let(::botIds).orEmpty()
        if (clean != null) inputHashes[stateFile.name] = hash(clean)
        for (botId in cachedBots) {
            val messages = readMessages(botFile(botId), key) ?: continue
            newestAnswer(messages)?.let { newestAnswers[botId] = it }
        }
        primed = true
    }

    private fun keyForRead(): ByteArray? {
        if (!keyFile.isFile) return null
        return try {
            unwrapKey(keyFile.readBytes()).also { require(it.size == KEY_BYTES) }
        } catch (_: Exception) {
            if (isLocked()) throw ArchiveLockedException()
            // The phone's key store can fail for a moment. The next write settles it.
            null
        }
    }

    /** Files of a key that does not open any more are lost, so a new key starts with an empty folder. */
    private fun keyForWrite(): ByteArray {
        keyForRead()?.let { return it }
        if (isLocked()) throw ArchiveLockedException()
        directory.deleteRecursively()
        resetCaches()
        val key = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
        writeRaw(keyFile, wrapKey(key))
        return key
    }

    private fun readObject(file: File, key: ByteArray): JSONObject? {
        val plain = readRaw(file, key) ?: return null
        return try {
            SafeJson.obj(plain.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    /** What has become too old since the last write goes from the file as well, not only from the screen. */
    private fun readMessages(file: File, key: ByteArray): JSONArray? {
        val stored = readArray(file, key) ?: return null
        val kept = recent(stored.objects())
        if (kept.size == stored.length()) return stored
        return JSONArray(kept).also { writeJson(file, it, key) }
    }

    private fun readArray(file: File, key: ByteArray): JSONArray? {
        val plain = readRaw(file, key) ?: return null
        return try {
            SafeJson.array(plain.toString(Charsets.UTF_8))
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    private fun readRaw(file: File, key: ByteArray): ByteArray? {
        if (!file.isFile) return null
        return try {
            val blob = file.readBytes()
            require(blob.size > 1 + IV_BYTES) { "short archive" }
            require(blob[0].toInt() == VERSION) { "old archive" }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, blob.copyOfRange(1, 1 + IV_BYTES)))
            cipher.updateAAD(file.name.toByteArray(Charsets.UTF_8))
            cipher.doFinal(blob.copyOfRange(1 + IV_BYTES, blob.size))
        } catch (error: Exception) {
            if (isLocked()) throw ArchiveLockedException()
            file.delete()
            null
        }
    }

    private fun writeJson(file: File, value: Any, key: ByteArray) {
        val iv = ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(file.name.toByteArray(Charsets.UTF_8))
        val plain = value.toString().toByteArray(Charsets.UTF_8)
        writeRaw(file, byteArrayOf(VERSION.toByte()) + iv + cipher.doFinal(plain))
    }

    private fun writeRaw(file: File, bytes: ByteArray) {
        directory.mkdirs()
        val temp = File(directory, file.name + ".tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) {
            file.writeBytes(bytes)
            temp.delete()
        }
    }

    private fun botFile(botId: String): File {
        val name = Base64.getUrlEncoder().withoutPadding().encodeToString(botId.toByteArray(Charsets.UTF_8))
        return File(directory, "bot-$name.bin")
    }

    /**
     * The same rule as on the screen (`mergeLatestPage`): Nod's page decides from its first known message on,
     * so what is gone there goes here, and a page that does not reach the stored part replaces it. Otherwise
     * a hole in the chat would look like the whole chat.
     */
    private fun merged(stored: JSONArray, page: JSONArray): JSONArray {
        val fresh = page.objects()
        val ids = fresh.mapTo(HashSet()) { it.optString("id") }
        val older = stored.objects().takeWhile { it.optString("id") !in ids }
        val all = if (older.size < stored.length()) older + fresh else fresh
        return JSONArray(recent(all).takeLast(MAX_MESSAGES))
    }

    private fun recent(messages: List<JSONObject>): List<JSONObject> = messages.filter { isRecent(it.optString("createdAt")) }

    private fun isRecent(time: String): Boolean =
        parseTime(time)?.isBefore(now().minusSeconds(RETENTION_SECONDS)) == false

    /** The chat list shows each helper's last message. It is text of a message, so it goes with the messages. */
    private fun withoutOldPreviews(state: JSONObject): JSONObject {
        val result = JSONObject(state.toString())
        for (bot in result.optJSONArray("bots")?.objects().orEmpty()) {
            val last = bot.optJSONObject("lastMessage") ?: continue
            if (isRecent(last.optString("at"))) continue
            bot.remove("lastMessage")
            bot.put("question", "")
        }
        return result
    }

    private companion object {
        const val VERSION = 1
        const val KEY_BYTES = 32
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val MAX_MESSAGES = 200
        const val RETENTION_SECONDS = 30L * 24 * 60 * 60
        const val TIME_STEP_SECONDS = 10L * 60
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val ENCRYPT_MODE = Cipher.ENCRYPT_MODE
        const val DECRYPT_MODE = Cipher.DECRYPT_MODE
    }
}

private fun botIds(state: JSONObject): Set<String> = state.optJSONArray("bots")?.objects()
    ?.mapTo(HashSet()) { it.optString("id") }.orEmpty()

private fun hash(value: Any): String = Base64.getEncoder().encodeToString(
    java.security.MessageDigest.getInstance("SHA-256").digest(value.toString().toByteArray(Charsets.UTF_8)),
)

private fun newestAnswer(messages: JSONArray): String? = messages.objects()
    .filter { it.optString("role") == "assistant" }
    .map { it.optString("createdAt") }.maxOrNull()

private fun parseTime(raw: String): Instant? = runCatching { OffsetDateTime.parse(raw).toInstant() }
    .recoverCatching { Instant.parse(raw) }.getOrNull()

private const val CLEARED = "chatClearedAt"

private fun cleanState(raw: JSONObject): JSONObject {
    val configuration = raw.optJSONObject("configuration")
    val result = JSONObject()
        .put("threadId", raw.optString("threadId"))
        .put("hasEarlierMessages", false)
        .put(CLEARED, if (raw.isNull(CLEARED)) "" else raw.optString(CLEARED))
        .put(
            "configuration",
            JSONObject()
                .put("llmReady", configuration?.optBoolean("llmReady") == true)
                .put("conversationResetEnabled", configuration?.optBoolean("conversationResetEnabled") == true),
        )
    val bots = JSONArray()
    for (source in raw.optJSONArray("bots")?.objects().orEmpty()) {
        val last = source.optJSONObject("lastMessage")
        val reply = source.optJSONObject("latestReply")
        val id = source.optString("id")
        if (id.isBlank()) continue
        bots.put(
            JSONObject()
                .put("id", id)
                .put("name", source.optString("name"))
                .put("job", source.optString("job"))
                .put("status", source.optString("status"))
                .put("question", source.optString("question"))
                .put("lastMessage", last?.let {
                    JSONObject().put("from", it.optString("from")).put("text", it.optString("text")).put("at", it.optString("at"))
                })
                .put("latestReply", reply?.let { JSONObject().put("at", it.optString("at")) }),
        )
    }
    return result.put("bots", bots)
}

private fun cleanArray(raw: JSONArray?): JSONArray {
    val result = JSONArray()
    for (source in raw?.objects().orEmpty()) {
        val clean = JSONObject()
        for (key in listOf(
            "id", "role", "text", "displayText", "createdAt", "botId", "answerChoicesPending", "cardChoice",
            "replyToMessageId", "replyQuote", "snippet", "passed", "retryable", "cardAnswer", "reaction", "assistantReaction",
            "speakerBotId", "speakerName", "presentation", "turnId", "streamId", "audioCaption",
        )) {
            if (source.has(key)) clean.put(key, source.opt(key))
        }
        source.optJSONObject("replyTo")?.let { reply ->
            val target = JSONObject()
            for (key in listOf("id", "role", "text")) if (reply.has(key)) target.put(key, reply.opt(key))
            clean.put("replyTo", target)
        }
        source.optJSONObject("approval")?.let { approval ->
            val fields = JSONArray()
            for (field in approval.optJSONArray("fields").objects()) {
                fields.put(JSONObject().put("label", field.optString("label")).put("value", field.optString("value")))
            }
            val target = JSONObject()
            for (key in listOf(
                "id", "state", "title", "decline", "app", "slug", "body", "bodyCut", "failure",
                "reason", "trustCheck",
            )) {
                if (approval.has(key)) target.put(key, approval.opt(key))
            }
            clean.put("approval", target.put("fields", fields))
        }
        source.optJSONObject("answerChoices")?.let { choices ->
            val options = JSONArray()
            for (option in choices.optJSONArray("options").objects()) {
                options.put(
                    JSONObject().put("id", option.optString("id")).put("label", option.optString("label"))
                        .put("description", option.optString("description")),
                )
            }
            clean.put("answerChoices", JSONObject().put("multiple", choices.optBoolean("multiple")).put("options", options))
        }
        source.optJSONObject("interaction")?.let { interaction ->
            clean.put(
                "interaction",
                JSONObject().put("id", interaction.optString("id")).put("status", interaction.optString("status"))
                    .put("selectedOptionIds", JSONArray(interaction.optJSONArray("selectedOptionIds")?.strings().orEmpty())),
            )
        }
        source.optJSONObject("choiceAnswer")?.let { answer ->
            clean.put(
                "choiceAnswer",
                JSONObject().put("text", answer.optString("text"))
                    .put("choiceIds", JSONArray(answer.optJSONArray("choiceIds")?.strings().orEmpty())),
            )
        }
        val attachments = JSONArray()
        for (attachment in source.optJSONArray("attachments").objects()) attachments.put(cleanAttachment(attachment))
        if (attachments.length() > 0) clean.put("attachments", attachments)
        val reactions = JSONArray()
        for (reaction in source.optJSONArray("reactions").objects()) {
            reactions.put(JSONObject().put("reaction", reaction.optString("reaction")).put("actor", reaction.optString("actor")))
        }
        if (reactions.length() > 0) clean.put("reactions", reactions)
        if (clean.optString("id").isNotBlank()) result.put(clean)
    }
    return result
}

private fun cleanAttachment(source: JSONObject): JSONObject {
    val clean = JSONObject()
    for (key in listOf("id", "name", "mimeType", "size", "title", "type", "groupId", "createdAt", "source")) {
        if (source.has(key)) clean.put(key, source.opt(key))
    }
    val version = source.opt("version")
    if (version is JSONObject) {
        val info = JSONObject()
        for (key in listOf("id", "title", "type", "version", "createdAt")) {
            if (version.has(key)) info.put(key, version.opt(key))
        }
        clean.put("version", info)
    } else if (version != null) {
        clean.put("version", version)
    }
    return clean
}

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

private fun JSONArray.strings(): List<String> = (0 until length()).map { optString(it) }

/** The non-exportable wrapping key is separate from drafts, settings and Tailscale. */
private object ChatArchiveKeys {
    private const val ALIAS = "nod-chat-archive"
    private const val PROVIDER = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12

    private fun store(): KeyStore = KeyStore.getInstance(PROVIDER).apply { load(null) }

    private fun key(): SecretKey {
        val existing = store().getKey(ALIAS, null) as? SecretKey
        if (existing != null) return existing
        return generate(strongBox = true)
    }

    private fun generate(strongBox: Boolean): SecretKey = try {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setUnlockedDeviceRequired(true)
                .setIsStrongBoxBacked(strongBox)
                .build(),
        )
        generator.generateKey()
    } catch (error: Exception) {
        if (!strongBox) throw error
        runCatching { store().deleteEntry(ALIAS) }
        generate(strongBox = false)
    }

    fun seal(key: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD("data-key.bin".toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        require(iv.size == IV_BYTES)
        return byteArrayOf(1, iv.size.toByte()) + iv + cipher.doFinal(key)
    }

    fun open(blob: ByteArray): ByteArray {
        require(blob.size > 2 + IV_BYTES && blob[0].toInt() == 1 && blob[1].toInt() == IV_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, blob.copyOfRange(2, 2 + IV_BYTES)))
        cipher.updateAAD("data-key.bin".toByteArray(Charsets.UTF_8))
        return cipher.doFinal(blob.copyOfRange(2 + IV_BYTES, blob.size))
    }

    fun erase() {
        val store = store()
        if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS)
    }
}
