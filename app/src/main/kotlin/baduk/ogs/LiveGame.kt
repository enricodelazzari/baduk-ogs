package baduk.ogs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.CoroutineContext

/** What follows from one move comes in several events: they are told together. */
private const val TOGETHER_MILLIS = 50L

/** How long to wait for a connection before sending something, and how long before giving up on its answer. */
private const val CONNECTION_MILLIS = 15_000L
private const val PATIENCE_MILLIS = 3_000L
private const val ANSWER_MILLIS = 8_000L
private const val RECONNECTION_MILLIS = 40_000L

/** What the user does in a game; a pass is [Move] without a point. */
sealed class Act {
    class Move(val number: Int, val point: Point?) : Act()
    data object Resign : Act()
    data object Cancel : Act()
    data object RequestUndo : Act()
    data object AcceptUndo : Act()

    /** Withdraws the request of the user, or refuses that of the opponent. */
    data object CancelUndo : Act()
    class SetRemoved(val stones: Set<Point>, val isRemoved: Boolean) : Act()
    class AcceptRemoved(val stones: Set<Point>) : Act()

    /** The game goes on. */
    data object RejectRemoved : Act()

    /** Writes in the chat; about the last move if there is no [number]. */
    class Chat(val text: String, val number: Int?) : Act()
}

/**
 * A game in which something can happen at any moment. The site is always right: what the user does is done only when the
 * site shows it, and nothing is sent twice. Everything is on the thread of [scope], but for [account], used on [io].
 */
class LiveGame(
    val id: Long,
    private val player: Player,
    private val account: Account,
    private val connection: LiveConnection,
    private val scope: CoroutineScope,
    private val io: CoroutineContext,
    private val onChat: (LiveGame, ChatNews) -> Unit = { _, _ -> },
    private val onChange: (LiveGame) -> Unit,
) : LiveConnection.Listener {

    private var record: GameRecord? = null

    private val chat = ChatLog(player)

    /** Null until the site has told it. */
    val game get() = record?.game

    /** Whether what is known came on this connection, so that nothing is missing. */
    var isCurrent = false
        private set

    val isPlayer get() = game?.isBlack(player.id) != null

    /** Whether what needs the socket can be done. */
    private val isReady get() = isCurrent && isPlayer && !isGuest
    val canChat get() = isReady
    val canCancel get() = isReady && game!!.isCancellable
    val canUndo get() = isReady && game!!.run { phase == PLAY && undo == null && !isTurnOf(player.id) && colors.lastOrNull() == isBlack(player.id) }

    private var isStopped = false
    private var telling: Job? = null
    private val acting = Mutex()

    /** Apart, so that a move never waits for a line. */
    private val chatting = Mutex()

    /** Goes up at every change, for who waits for one. */
    private val changes = MutableStateFlow(0)
    private var refusal: String? = null
    private var chatRefusal: String? = null
    private var isChanged = false

    fun start() {
        connection.add(this)
        // The socket needs some seconds, or cannot be reached, or does not know the user and the game is private.
        scope.launch {
            if (connection.isConnected) delay(PATIENCE_MILLIS)
            if (record != null || isStopped) return@launch
            val read = try {
                withContext(io) { account.game(id) }
            } catch (_: OgsException) {
                return@launch
            }
            if (record == null && !isStopped) {
                record = read
                changed()
            }
        }
    }

    fun stop() {
        isStopped = true
        telling?.cancel()
        connection.remove(this)
        connection.send("game/disconnect", about())
        changes.value++
    }

    /** Again for who has just begun to look. */
    fun tell() {
        telling?.cancel()
        telling = null
        isChanged = true
        chat.repeat()
        tellNews()
    }

    private fun tellNews() {
        telling?.cancel()
        telling = null
        val game = game ?: return
        if (isStopped) return
        if (isChanged) onChange(this)
        isChanged = false
        // Without the socket nothing is known of it.
        if (isCurrent) chat.news(game)?.let { onChat(this, it) }
    }

    private fun changed(isGame: Boolean = true) {
        isChanged = isChanged || isGame
        changes.value++
        if (telling?.isActive == true) return
        telling = scope.launch {
            delay(TOGETHER_MILLIS)
            // Not to be cancelled by what it does.
            telling = null
            tellNews()
        }
    }

    private fun about() = JSONObject().put("game_id", id)

    // What the site says

    override fun onState(state: LiveConnection.State) {
        if (connection.isConnected) {
            isCurrent = false
            enter()
        } else if (isCurrent) {
            isCurrent = false
            changed()
        }
        changes.value++
    }

    override fun onEvent(name: String, data: Any?) {
        if (name == "net/pong") {
            if (isCurrent && isPlayer && game?.isLive == true) connection.send("game/latency", about().put("latency", connection.latency))
            return
        }
        val event = name.removePrefix("game/$id/")
        when {
            event == name -> return
            event == "gamedata" -> {
                val oldPhase = game?.phase
                record = try {
                    GameRecord(data as? JSONObject ?: return)
                } catch (e: OgsException) {
                    refusal = "${e.problem}: ${e.details}"
                    changes.value++
                    return
                }
                // The lines come after it.
                if (!isCurrent) chat.reset()
                isCurrent = true
                if (game?.phase != oldPhase) chat.repeat()
            }
            event == "error" -> {
                val error = data?.let(::errorText) ?: "?"
                // It does not say of what.
                if (acting.isLocked) refusal = error else chatRefusal = error
                changes.value++
                return
            }
            !isCurrent -> return
            chat.apply(event, data) -> return changed(isGame = false)
            event !in Events -> return
            record?.apply(event, data) == false -> resync()
        }
        changed()
    }

    /** Only after leaving it the site tells the whole game again. */
    private fun resync() {
        isCurrent = false
        connection.send("game/disconnect", about())
        enter()
    }

    private fun enter() = connection.send("game/connect", about().put("chat", true))

    // What the user does

    /** Ends when the site shows that it happened; otherwise throws an [OgsException]. */
    suspend fun act(act: Act) {
        if (act is Act.Chat) chatting.withLock { write(act) } else acting.withLock { play(act) }
    }

    private suspend fun play(act: Act) {
        refusal = null
        val isOnlyRest = act is Act.Move && game?.isLive == false && !isCurrent && !waitFor(READY_MILLIS) { isCurrent || isGuest }
        if (isOnlyRest || isGuest && act is Act.Move && game?.isLive == false) playByRest(act) else playBySocket(act)
        isChanged = true
        tellNews()
    }

    private val isGuest get() = connection.state == LiveConnection.State.GUEST

    private suspend fun waitFor(millis: Long, isReady: () -> Boolean): Boolean =
        withTimeoutOrNull(millis) { changes.first { isStopped || isReady() } } != null && !isStopped

    /** Waits until the user can do something through the socket. */
    private suspend fun ready(): OpenGame {
        val isConnected = waitFor(CONNECTION_MILLIS) { isCurrent || isGuest }
        if (isGuest) throw connection.problem ?: OgsException(Problem.LIVE_UNAVAILABLE)
        val game = game
        if (!isConnected || !isCurrent || game == null) throw OgsException(Problem.NO_CONNECTION, connection.problem?.details)
        return game
    }

    /** Sends the line once; it is written when it comes back from the site. */
    private suspend fun write(act: Act.Chat) {
        val text = cleanText(act.text, Int.MAX_VALUE)
        if (text.isEmpty() || text.length > WRITTEN_LENGTH) throw OgsException(Problem.CHAT_REFUSED, "${text.length} characters")
        val before = ready()
        if (!isPlayer) throw OgsException(Problem.CHAT_REFUSED, "The user does not play in this game")
        val old = chat.ids
        fun isWritten() = isCurrent && chat.has { it.id !in old && it.player.id == player.id && it.text == text }

        chatRefusal = null
        val sentOn = connection.number
        val line = about().put("type", "main").put("move_number", act.number ?: before.moves.size).put("body", text)
        val isSent = connection.send("game/chat", line) { _, error ->
            if (error != null) chatRefusal = error
            changes.value++
        }
        if (!isSent) throw OgsException(Problem.NO_CONNECTION)
        waitFor(ANSWER_MILLIS) { isWritten() || chatRefusal != null || connection.number != sentOn || !connection.isConnected }
        if (!isWritten()) {
            chatRefusal?.let { throw OgsException(Problem.CHAT_REFUSED, it) }
            // Entering the game again tells all the lines, without disturbing the rest as a new connection would.
            if (connection.number == sentOn && connection.isConnected && !isStopped) resync()
            waitFor(RECONNECTION_MILLIS) { isCurrent }
            if (!waitFor(LINES_MILLIS) { isWritten() }) throw OgsException(Problem.NO_ANSWER, connection.problem?.details)
        }
        tellNews()
    }

    private suspend fun playBySocket(act: Act) {
        val before = ready()
        val isDone = check(act, before) ?: return
        fun isDoneNow() = isCurrent && isDone(game!!)

        val sentOn = connection.number
        fun answer(error: String?) {
            if (error != null) refusal = error
            changes.value++
        }
        if (!connection.send(nameOf(act), contentOf(act, before)) { _, error -> answer(error) }) {
            throw OgsException(Problem.MOVE_NOT_RECEIVED)
        }
        waitFor(ANSWER_MILLIS) { isDoneNow() || refusal != null || connection.number != sentOn || !connection.isConnected }
        if (isDoneNow()) return
        refusal?.let { throw OgsException(Problem.MOVE_REFUSED, it) }
        // What happened is only clear from the whole game, read on a new connection.
        if (connection.number == sentOn && connection.isConnected && !isStopped) connection.restart()
        val isKnown = waitFor(RECONNECTION_MILLIS) { isCurrent && connection.number != sentOn }
        if (!isKnown) throw OgsException(Problem.NO_ANSWER, connection.problem?.details)
        if (!isDoneNow()) throw OgsException(Problem.MOVE_NOT_RECEIVED)
    }

    /** Refuses what is no longer possible. Returns what tells that it is done, or null if it already is. */
    private fun check(act: Act, before: OpenGame): ((OpenGame) -> Boolean)? {
        val isBlack = before.isBlack(player.id) ?: refuse("The user does not play in this game")
        val isAsked = before.undo?.isBlack
        val count = before.moves.size
        val isDone: (OpenGame) -> Boolean = when (act) {
            is Act.Move -> { game ->
                val isThere = game.moves.size > act.number && act.number >= 0
                isThere && game.moves[act.number] == act.point && game.colors[act.number] == isBlack
            }
            Act.Resign, Act.Cancel -> { game -> game.phase == FINISHED }
            Act.RequestUndo -> { game -> game.undo?.isBlack == isBlack || game.moves.size < count }
            Act.AcceptUndo -> { game -> game.moves.size < count }
            Act.CancelUndo -> { game -> game.undo == null }
            is Act.SetRemoved -> { game -> game.phase != REMOVAL || act.stones.all { it in game.removed == act.isRemoved } }
            is Act.AcceptRemoved -> { game -> game.phase == FINISHED || game.acceptedBy.any { it.id == player.id } }
            Act.RejectRemoved -> { game -> game.phase == PLAY }
            is Act.Chat -> error("Not a move")
        }
        val isPossible = when (act) {
            is Act.Move -> isDone(before) || before.isTurnOf(player.id) && act.number == count
            Act.Resign -> before.phase != FINISHED
            Act.Cancel -> before.isCancellable
            Act.RequestUndo -> before.phase == PLAY && count > 0
            Act.AcceptUndo -> isAsked == !isBlack
            Act.CancelUndo -> isAsked != null
            is Act.SetRemoved, Act.RejectRemoved -> before.phase == REMOVAL
            // Not something else than what the user saw.
            is Act.AcceptRemoved -> before.phase == REMOVAL && act.stones == before.removed
            is Act.Chat -> false
        }
        if (!isPossible) refuse("Not possible now: ${before.phase}, move $count")
        return isDone.takeUnless { it(before) }
    }

    private fun refuse(details: String): Nothing = throw OgsException(Problem.MOVE_REFUSED, details)

    private fun nameOf(act: Act) = when (act) {
        is Act.Move -> "game/move"
        Act.Resign -> "game/resign"
        Act.Cancel -> "game/cancel"
        Act.RequestUndo -> "game/undo/request"
        Act.AcceptUndo -> "game/undo/accept"
        Act.CancelUndo -> "game/undo/cancel"
        is Act.SetRemoved -> "game/removed_stones/set"
        is Act.AcceptRemoved -> "game/removed_stones/accept"
        Act.RejectRemoved -> "game/removed_stones/reject"
        is Act.Chat -> "game/chat"
    }

    private fun contentOf(act: Act, before: OpenGame): JSONObject = about().apply {
        when (act) {
            is Act.Move -> put("move", lettersOf(act.point))
            Act.RequestUndo -> put("move_number", before.moves.size)
            Act.AcceptUndo, Act.CancelUndo -> put("move_number", before.undo?.moveNumber)
            is Act.SetRemoved -> put("removed", act.isRemoved).put("stones", act.stones.joinToString("", transform = ::lettersOf))
            // In the same order as the site: it compares the texts.
            is Act.AcceptRemoved -> put("stones", record!!.data.text("removed")).put("strict_seki_mode", false)
            else -> {}
        }
    }

    /** Sends the move once, then reads the game to see what happened. */
    private suspend fun playByRest(act: Act.Move) {
        suspend fun read() = withContext(io) { account.game(id) }.also { if (!isCurrent) record = it }.game
        val isDone = check(act, read()) ?: return
        val failure = try {
            withContext(io) { account.play(id, act.point) }
            null
        } catch (e: OgsException) {
            if (e.problem in NotSent) throw e
            e
        }
        val isPlayed = try {
            isDone(read())
        } catch (e: OgsException) {
            if (failure == null) return
            if (failure.code !in 400..499) throw OgsException(Problem.NO_ANSWER, e.details)
            false
        }
        if (isPlayed || failure == null) return
        throw OgsException(if (failure.code in 400..499) Problem.MOVE_REFUSED else Problem.MOVE_NOT_RECEIVED, failure.details, failure.code)
    }

    private companion object {
        /** A game of correspondence can also be played in another way. */
        const val READY_MILLIS = 4_000L

        /** The lines come just after the game. */
        const val LINES_MILLIS = 2_000L

        val Events = setOf(
            "move", "clock", "phase", "removed_stones", "removed_stones_accepted", "undo_requested", "undo_accepted", "undo_canceled",
        )
    }
}

/** With these the site did nothing. */
val NotSent = listOf(Problem.SIGNED_OUT, Problem.NO_CONNECTION, Problem.TOO_MANY_REQUESTS)
