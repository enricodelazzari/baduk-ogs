package baduk.ogs

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** The longest line the user can write, and the longest one shown of the others. */
const val WRITTEN_LENGTH = 300
private const val READ_LENGTH = 1000
private const val NAME_LENGTH = 60

/** How many lines Baduk receives, and how many are kept, also with those that can only be read after the game. */
private const val MOST_LINES = 500
private const val MOST_KEPT = 1000

/** How long reading the chat of the games in progress can take, and how long after the last answer nothing else comes. */
private const val READING_MILLIS = 20_000L
private const val SILENCE_MILLIS = 1_000L

/** Between a game and the next, not to ask for all of them at once. */
private const val SPACE_MILLIS = 50L

private const val MAIN = "main"
private const val PRIVATE = "malkovich"

class ChatLine(
    val id: String,
    val player: Player,
    /** Where it was written, as OGS calls it. */
    private val channel: String,
    val text: String,
    /** Or it is a variation, or something else that is not words. */
    val isPlain: Boolean,
    /** In milliseconds since 1970, by the clock of the site. */
    val at: Long,
    /** Null when it is not about a move. */
    val moveNumber: Int?,
) {
    /**
     * The site sends more than who plays should read: also the private thoughts of the opponent, in which a program
     * writes who is winning. Those, and the words of who watches, only come after the game.
     */
    fun isFor(reader: Player, game: OpenGame): Boolean = when (channel) {
        MAIN -> true
        PRIVATE -> isPlain && (player.id == reader.id || game.phase == FINISHED)
        "spectator" -> player.id == reader.id || game.phase == FINISHED || game.isBlack(reader.id) == null
        else -> player.id == reader.id
    }

    val kind get() = if (!isPlain) "other" else if (channel == PRIVATE) PRIVATE else MAIN
}

/** What changed in the lines that the user can read: [isWhole] when the [lines] are all of them. */
class ChatNews(val isWhole: Boolean, val lines: List<ChatLine>, val removed: List<String>)

/** Null when it cannot be understood. The [data] comes from other people: nothing in it can be trusted. */
fun parseChatLine(data: JSONObject): ChatLine? {
    val line = data.optJSONObject("line") ?: return null
    val id = line.text("chat_id").ifEmpty { return null }
    val body = line.opt("body").orNull()
    val text = when {
        body is String -> body
        body is JSONObject && body.text("type") == "translated" -> body.text(Locale.getDefault().language).ifEmpty { body.text("en") }
        else -> null
    }
    val name = cleanText(line.text("username"), NAME_LENGTH).ifEmpty { "?" }
    return ChatLine(
        id.take(100),
        parsePlayer(line).copy(id = line.optLong("player_id"), name = name),
        data.text("channel").ifEmpty { line.text("channel") }.ifEmpty { MAIN },
        cleanText(text.orEmpty(), READ_LENGTH),
        isPlain = text != null,
        at = millis(line.optDouble("date", 0.0).takeUnless { it.isNaN() }?.toLong() ?: 0),
        moveNumber = if (line.isNull("move_number")) null else line.optInt("move_number"),
    )
}

/** Without what could hide or reorder the text around it, on one line. */
fun cleanText(text: String, length: Int): String {
    val clean = StringBuilder()
    text.codePoints().forEach { code ->
        when (Character.getType(code).toByte()) {
            Character.CONTROL, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> clean.append(' ')
            // The joiner keeps some emoji together, and some letters apart.
            Character.FORMAT -> if (code == 0x200C || code == 0x200D) clean.appendCodePoint(code)
            Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED -> {}
            else -> clean.appendCodePoint(code)
        }
    }
    val trimmed = clean.trim().replace(Regex("\\s+"), " ")
    if (trimmed.length <= length) return trimmed
    val end = if (trimmed[length - 1].isHighSurrogate()) length - 1 else length
    return trimmed.substring(0, end) + "…"
}

/** The lines of a game as the site tells them, and what of them has not been told yet to Baduk. */
class ChatLog(private val reader: Player) {

    private val lines = LinkedHashMap<String, ChatLine>()
    private val added = LinkedHashSet<String>()
    private val removed = LinkedHashSet<String>()
    private var isWhole = false

    val ids: Set<String> get() = lines.keys.toSet()

    fun has(isRight: (ChatLine) -> Boolean) = lines.values.any(isRight)

    /** The site begins to tell them all. */
    fun reset() {
        lines.clear()
        repeat()
    }

    /** All of them must be told again. */
    fun repeat() {
        isWhole = true
        added.clear()
        removed.clear()
    }

    /** Returns false when the event is not about the chat. */
    fun apply(event: String, data: Any?): Boolean {
        val json = data as? JSONObject
        when (event) {
            "chat" -> {
                val line = json?.let(::parseChatLine) ?: return true
                lines[line.id] = line
                added += line.id
                removed -= line.id
                if (lines.size > MOST_KEPT) lines.remove(lines.keys.first())
            }
            "chat/remove" -> {
                val ids = json?.optJSONArray("chat_ids") ?: data as? JSONArray ?: return true
                for (index in 0 until ids.length()) {
                    val id = ids.optString(index)
                    if (lines.remove(id) != null) removed += id
                    added -= id
                }
            }
            "reset-chats" -> reset()
            else -> return false
        }
        return true
    }

    /** Null when there is nothing new. */
    fun news(game: OpenGame): ChatNews? {
        val readable = lines.values.filter { it.isFor(reader, game) }.takeLast(MOST_LINES)
        val news = ChatNews(isWhole, if (isWhole) readable else readable.filter { it.id in added }, removed.toList())
        val isNew = isWhole || news.lines.isNotEmpty() || news.removed.isNotEmpty()
        isWhole = false
        added.clear()
        removed.clear()
        return news.takeIf { isNew }
    }
}

/** A game of [readChats] with all its lines that the user can read. */
class ChattedGame(val game: OpenGame, val lines: List<ChatLine>)

/**
 * Reads the games with these [ids] and their chats, which are not in the REST API, through a connection that lasts some
 * seconds. Waits for them. It tries once: a game that did not arrive is missing.
 */
fun readChats(identify: () -> LiveIdentity, player: Player, ids: Collection<Long>): Map<Long, ChattedGame> {
    val games = mutableMapOf<Long, GameRecord>()
    val logs = ids.associateWith { ChatLog(player) }
    val waiting = ids.toMutableSet()
    runBlocking {
        // All on this thread, but for asking who the user is.
        val connection = LiveConnection(CoroutineScope(coroutineContext), identify)
        val connected = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        var count = 0
        connection.add(object : LiveConnection.Listener {
            override fun onState(state: LiveConnection.State) {
                if (connection.isConnected) connected.complete(Unit)
                else if (connection.problem != null) for (wait in listOf(connected, finished)) wait.complete(Unit)
            }

            override fun onEvent(name: String, data: Any?) {
                val (id, event) = Regex("game/(\\d+)/(.+)").matchEntire(name)?.destructured ?: return
                val log = logs[id.toLong()] ?: return
                count++
                if (event == "gamedata") {
                    try {
                        games[id.toLong()] = GameRecord(data as? JSONObject ?: return)
                    } catch (_: OgsException) {
                        waiting -= id.toLong()
                    }
                }
                log.apply(event, data)
                // It comes after the game, and just before the lines.
                if (event == "reset-chats") waiting -= id.toLong()
                if (waiting.isEmpty()) finished.complete(Unit)
            }
        })
        connection.open()
        withTimeoutOrNull(READING_MILLIS) {
            connected.await()
            for (id in ids) {
                connection.send("game/connect", JSONObject().put("game_id", id).put("chat", true))
                delay(SPACE_MILLIS)
            }
            finished.await()
            // It does not try again by itself.
            if (!connection.isConnected) return@withTimeoutOrNull
            do {
                val before = count
                delay(SILENCE_MILLIS)
            } while (count != before && connection.isConnected)
        }
        connection.close()
    }
    return games.filterKeys { it !in waiting }.mapValues { (id, record) ->
        ChattedGame(record.game, logs.getValue(id).news(record.game)?.lines.orEmpty())
    }
}
