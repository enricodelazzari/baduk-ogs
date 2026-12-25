package baduk.ogs

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeParseException

data class Point(val x: Int, val y: Int)

/** The sides of the boards that can be played. */
val BoardSizes = 1..25

const val PLAY = "play"
const val REMOVAL = "stone removal"
const val FINISHED = "finished"

/** What is left to a player; the times are in milliseconds, and what the system does not use is 0. */
data class Side(val main: Long, val periods: Int = 0, val period: Long = 0, val stones: Int = 0) {
    /** Before losing on time without playing. */
    val total get() = main + if (periods > 0) periods * period else period
}

/** The moments are those of the clock of the site, in milliseconds since 1970. */
class GameClock(
    /** Who has to move. */
    val isBlack: Boolean,
    val black: Side,
    val white: Side,
    /** When who has to move began to lose the time of their [Side]. */
    val since: Long,
    /** Since when it stands still, or null. */
    val pausedAt: Long?,
    /** In the first moves of a live game nobody loses time, but the move must come before this; or null. */
    val startsBy: Long?,
    val hasLimit: Boolean,
) {
    fun of(isBlack: Boolean) = if (isBlack) black else white

    /** Of who has to move, at a moment. */
    fun at(now: Long): Side {
        val side = of(isBlack)
        if (startsBy != null || !hasLimit) return side
        // While paused the time stands still, except that who moves then receives the time of the next move.
        val used = (maxOf(pausedAt ?: now, since) - since).coerceAtMost(side.total)
        if (used < side.main) return side.copy(main = side.main - used)
        val overtime = used - side.main
        return when {
            side.periods > 0 -> {
                val left = side.periods - (overtime / side.period).toInt()
                if (left > 0) Side(0, left, side.period - overtime % side.period) else Side(0, 0, 0)
            }
            else -> side.copy(main = 0, period = side.period - overtime)
        }
    }
}

/** Somebody asks to take back the moves after [moveNumber]; [isBlack] says who. */
class UndoRequest(val moveNumber: Int, val isBlack: Boolean)

/** How the site counts, with the points of each. */
class Score(val black: Double, val white: Double, val blackPoints: List<Point>, val whitePoints: List<Point>)

class GameResult(
    /** Whether Black won, or null when nobody did. */
    val isBlackWinner: Boolean?,
    val outcome: String,
    /** In milliseconds since 1970, or 0. */
    val endedAt: Long,
)

/** A game, in progress or just finished. */
class OpenGame(
    val id: Long,
    val name: String,
    val black: Player,
    val white: Player,
    val width: Int,
    val height: Int,
    val rules: String,
    val isRanked: Boolean,
    val handicap: Int,
    val komi: Double,
    val time: TimeRule,
    val isLive: Boolean,
    val isPausedOnWeekends: Boolean,
    /** The stones on the board before the first move. */
    val blackSetup: List<Point>,
    val whiteSetup: List<Point>,
    val isBlackFirst: Boolean,
    /** A pass is null. */
    val moves: List<Point?>,
    /** Whether each move is of Black: they do not always alternate. */
    val colors: List<Boolean>,
    val phase: String,
    /** Null when it is over. */
    val clock: GameClock?,
    val undo: UndoRequest?,
    val removed: Set<Point>,
    /** Who has accepted the [removed] stones. */
    val acceptedBy: Set<Player>,
    /** When the site ends the removal by itself, in its milliseconds, or null. */
    val removalEndsBy: Long?,
    val score: Score?,
    /** Only when it is finished. */
    val result: GameResult?,
    /** Whether it can still be cancelled, as if it had not begun. */
    val isCancellable: Boolean,
) {
    val isPaused get() = clock?.pausedAt != null
    val isBlackToPlay get() = clock?.isBlack == true

    fun isTurnOf(playerId: Long) = phase == PLAY && clock != null && (if (clock.isBlack) black else white).id == playerId

    /** Null for who only watches. */
    fun isBlack(playerId: Long): Boolean? = if (black.id == playerId) true else if (white.id == playerId) false else null

    fun opponentOf(playerId: Long) = if (black.id == playerId) white else black

    /** Null without a limit. */
    fun timeLeft(isBlack: Boolean, now: Long): Long? = clock?.takeIf { it.hasLimit }?.run {
        if (isBlack == this.isBlack) startsBy?.let { (it - now).coerceAtLeast(0) } ?: at(now).total else of(isBlack).total
    }
}

/** Of /games/ID/, which has the same things as the socket and something around them. */
fun gameDataOf(json: JSONObject): JSONObject = parsing {
    val data = json.getJSONObject("gamedata")
    fun complete(name: String, value: Any?) {
        if (data.isNull(name) && value.orNull() != null) data.put(name, value)
    }
    complete("game_id", json.opt("id"))
    complete("game_name", json.opt("name"))
    complete("ranked", json.opt("ranked"))
    val players = json.optJSONObject("players")
    complete("players", players)
    if (data.text("phase") == FINISHED) {
        complete("outcome", json.opt("outcome"))
        val winner = listOf("black_lost" to "white", "white_lost" to "black").filter { (lost, _) -> json.optBoolean(lost) }
        complete("winner", winner.singleOrNull()?.second)
        try {
            complete("end_time", Instant.parse(json.text("ended")).toEpochMilli())
        } catch (_: DateTimeParseException) {
            // Not known yet.
        }
    }
    data
}

/** Reads what the site knows of a game, as "gamedata" of the socket has it. */
fun parseOpenGame(data: JSONObject): OpenGame = parsing {
    val control = data.optJSONObject("time_control") ?: JSONObject()
    val players = data.getJSONObject("players")
    val black = parsePlayer(players.getJSONObject("black"))
    val white = parsePlayer(players.getJSONObject("white"))
    val width = data.getInt("width")
    val height = data.getInt("height")
    if (width !in BoardSizes || height !in BoardSizes) throw OgsException(Problem.BAD_ANSWER, "Board of $width×$height")
    fun points(text: String) = pointsIn(text).filter { it.x < width && it.y < height }

    val handicap = data.optInt("handicap")
    val freeStones = if (data.optBoolean("free_handicap_placement")) handicap else 0
    val moves = mutableListOf<Point?>()
    val colors = mutableListOf<Boolean>()
    var isBlack = data.text("initial_player") != "white"
    val movesJson = data.getJSONArray("moves")
    for (index in 0 until movesJson.length()) {
        val move = movesJson.getJSONArray(index)
        moves += Point(move.getInt(0), move.getInt(1)).takeIf { it.x in 0 until width && it.y in 0 until height }
        // The site writes there the clock of who moved.
        val more = move.optJSONObject(4)
        if (more?.has("black_clock") == true) isBlack = true else if (more?.has("white_clock") == true) isBlack = false
        colors += isBlack
        // Black puts all the stones of the handicap before White plays.
        if (index + 1 >= freeStones) isBlack = !isBlack
    }

    val phase = data.text("phase")
    val clockJson = data.optJSONObject("clock") ?: JSONObject()
    val removed = points(data.text("removed")).toSet()
    val initial = data.optJSONObject("initial_state")
    val isBlackToPlay = clockJson.optLong("current_player") == black.id
    val maxMoves = 5 + if (freeStones > 0) freeStones else 1
    OpenGame(
        id = data.getLong("game_id"),
        name = data.text("game_name"),
        black = black,
        white = white,
        width = width,
        height = height,
        rules = data.text("rules"),
        isRanked = data.optBoolean("ranked"),
        handicap = handicap,
        komi = data.optDouble("komi", 0.0).takeUnless { it.isNaN() } ?: 0.0,
        time = parseTimeRule(control) ?: TimeRule("none"),
        isLive = control.text("speed").let { it.isNotEmpty() && it != "correspondence" },
        isPausedOnWeekends = control.optBoolean("pause_on_weekends"),
        blackSetup = points(initial?.text("black").orEmpty()),
        whiteSetup = points(initial?.text("white").orEmpty()),
        isBlackFirst = data.text("initial_player") != "white",
        moves = moves,
        colors = colors,
        phase = phase,
        clock = if (phase == FINISHED) null else parseClock(data, clockJson, control, isBlackToPlay),
        undo = parseUndo(data, black, isBlackToPlay),
        removed = removed,
        acceptedBy = if (phase != REMOVAL) emptySet() else listOf("black" to black, "white" to white).filter { (color, _) ->
            players.getJSONObject(color).let { !it.isNull("accepted_stones") && points(it.text("accepted_stones")).toSet() == removed }
        }.map { it.second }.toSet(),
        removalEndsBy = clockJson.optLong("stone_removal_expiration").takeIf { it > 0 && phase == REMOVAL },
        score = data.optJSONObject("score")?.let { score ->
            val (forBlack, forWhite) = listOf("black", "white").map { score.optJSONObject(it) ?: return@let null }
            Score(
                forBlack.getDouble("total"), forWhite.getDouble("total"),
                points(forBlack.text("scoring_positions")), points(forWhite.text("scoring_positions")),
            )
        },
        result = if (phase == FINISHED) parseResult(data, black, white) else null,
        isCancellable = phase == PLAY && moves.size < maxMoves && data.optLong("tournament_id") == 0L && data.optLong("ladder_id") == 0L,
    )
}

/** Letters two by two, column and row from the top left. */
fun pointsIn(text: String): List<Point> =
    text.chunked(2).filter { it.length == 2 }.map { Point(it[0] - 'a', it[1] - 'a') }.filter { it.x >= 0 && it.y >= 0 }

/** The contrary of [pointsIn]; a pass is null. */
fun lettersOf(point: Point?): String = if (point == null) ".." else "${'a' + point.x}${'a' + point.y}"

private fun parseUndo(data: JSONObject, black: Player, isBlackToPlay: Boolean): UndoRequest? {
    if (data.isNull("undo_requested") || data.text("phase") != PLAY) return null
    val asker = data.optLong("undo_requested_by")
    // An old request does not say it: then it is of who has just moved.
    return UndoRequest(data.optInt("undo_requested"), if (asker > 0) asker == black.id else !isBlackToPlay)
}

private fun parseResult(data: JSONObject, black: Player, white: Player): GameResult {
    val end = data.optLong("end_time")
    return GameResult(
        isBlackWinner = when (data.text("winner")) {
            "black", "${black.id}" -> true
            "white", "${white.id}" -> false
            else -> null
        },
        outcome = data.text("outcome"),
        endedAt = millis(end),
    )
}

/** Some moments are in seconds. */
private fun millis(moment: Long) = if (moment in 1 until 100_000_000_000) moment * 1000 else moment

private fun parseClock(data: JSONObject, clock: JSONObject, control: JSONObject, isBlack: Boolean): GameClock {
    val system = control.text("system").ifEmpty { control.text("time_control") }
    val black = parseSide(clock.optJSONObject("black_time"), control)
    val white = parseSide(clock.optJSONObject("white_time"), control)
    val expiration = clock.optLong("expiration")
    val lastMove = clock.optLong("last_move")
    val pausedSince = listOf(data, clock).map { millis(it.optLong("paused_since")) }.firstOrNull { it > 0 }
    // The moment of the last pause stays also when it is over: then nothing is left in the control.
    val isPaused = if (data.isNull("pause_control")) data.optLong("paused_since") > 0
    else (data.optJSONObject("pause_control")?.length() ?: 0) > 0
    return GameClock(
        isBlack = isBlack,
        black = black,
        white = white,
        // The same as the last move, except after a pause or a penalty.
        since = if (expiration > 0) expiration - (if (isBlack) black else white).total else lastMove,
        pausedAt = if (isPaused) maxOf(pausedSince ?: lastMove, lastMove) else null,
        startsBy = expiration.takeIf { clock.optBoolean("start_mode") && it > 0 },
        hasLimit = expiration > 0 && system != "none",
    )
}

/** The seconds of the site can have decimals. */
private fun parseSide(time: JSONObject?, control: JSONObject): Side {
    fun JSONObject.time(name: String) = (optDouble(name, 0.0).takeUnless { it.isNaN() } ?: 0.0).times(1000).toLong().coerceAtLeast(0)
    // The same time for every move.
    if (time == null) return Side(control.time("per_move"))
    val main = time.time("thinking_time")
    val periods = time.optInt("periods")
    return when {
        periods > 0 -> {
            val period = time.time("period_time").takeIf { it > 0 } ?: control.time("period_time")
            if (period > 0) Side(main, periods, period) else Side(main)
        }
        time.has("block_time") || time.has("moves_left") -> Side(main, 0, time.time("block_time"), time.optInt("moves_left"))
        else -> Side(main)
    }
}

/** A game as the site told it, kept up to date by the events that follow. */
class GameRecord(val data: JSONObject) {

    var game = parseOpenGame(data)
        private set

    /** Returns false when it cannot be followed, and the whole game must be asked again. */
    fun apply(event: String, content: Any?): Boolean = try {
        val isUnderstood = change(event, content)
        if (isUnderstood) game = parseOpenGame(data)
        isUnderstood
    } catch (_: org.json.JSONException) {
        false
    } catch (_: OgsException) {
        false
    }

    private fun change(event: String, content: Any?): Boolean {
        val json = content as? JSONObject
        when (event) {
            "move" -> return addMove(json ?: return false)
            "clock" -> setClock(json ?: return false)
            "phase" -> {
                val phase = (content as? String).orEmpty().ifEmpty { return false }
                if (phase == data.text("phase")) return true
                data.put("phase", phase)
                if (phase != FINISHED) forgetRemoval()
                if (phase == PLAY) data.optJSONObject("pause_control")?.remove("stone-removal")
                // How it ended comes with the whole game.
                if (phase == FINISHED && data.isNull("outcome")) return false
            }
            "removed_stones" -> {
                if (json == null) return false
                if (json.has("all_removed")) data.put("removed", json.text("all_removed"))
                else if (json.has("stones")) {
                    val old = pointsIn(data.text("removed"))
                    val changed = pointsIn(json.text("stones")).toSet()
                    data.put("removed", (if (json.optBoolean("removed")) old + (changed - old.toSet()) else old - changed).joinToString("", transform = ::lettersOf))
                }
                data.put("score", json.optJSONObject("score"))
            }
            "removed_stones_accepted" -> accept(json ?: return false)
            "undo_requested" -> {
                forgetUndo()
                data.put("undo_requested", json?.optInt("move_number") ?: "$content".toIntOrNull() ?: return false)
                data.put("undo_requested_by", json?.optLong("requested_by")).put("undo_requested_move_count", json?.optInt("undo_move_count"))
            }
            "undo_canceled" -> forgetUndo()
            "undo_accepted" -> {
                val count = json?.optInt("undo_move_count")?.takeIf { it > 0 }
                    ?: data.optInt("undo_requested_move_count").takeIf { it > 0 } ?: 1
                val moves = data.getJSONArray("moves")
                if (data.isNull("undo_requested") || moves.length() < count) return false
                repeat(count) { moves.remove(moves.length() - 1) }
                forgetUndo()
            }
        }
        return true
    }

    private fun addMove(json: JSONObject): Boolean {
        val moves = data.getJSONArray("moves")
        val number = json.optInt("move_number", moves.length() + 1)
        // It came twice.
        if (number <= moves.length()) return true
        if (number > moves.length() + 1) return false
        val move = when (val move = json.opt("move")) {
            is JSONArray -> if (move.opt(0) is JSONArray) move.getJSONArray(0) else move
            is String -> pointsIn(move).firstOrNull().let { JSONArray(listOf(it?.x ?: -1, it?.y ?: -1)) }
            else -> return false
        }
        moves.put(move)
        forgetUndo()
        return true
    }

    private fun setClock(json: JSONObject) {
        data.put("clock", json)
        val pause = json.optJSONObject("pause") ?: return
        if (pause.optBoolean("paused")) {
            data.put("paused_since", pause.optLong("paused_since")).put("pause_control", pause.optJSONObject("pause_control"))
        } else {
            data.put("pause_control", JSONObject())
        }
    }

    private fun accept(json: JSONObject) {
        val players = data.getJSONObject("players")
        val by = json.optLong("player_id")
        data.put("removed", json.text("stones"))
        for (color in listOf("black", "white")) {
            val player = players.getJSONObject(color)
            if (by == 0L || by == player.optLong("id")) player.put("accepted_stones", json.text("stones"))
        }
        for (name in listOf("score", "outcome", "winner", "end_time")) if (!json.isNull(name)) data.put(name, json.get(name))
        if (json.text("phase") == FINISHED) data.put("phase", FINISHED)
    }

    private fun forgetRemoval() {
        data.remove("removed")
        data.remove("score")
        val players = data.getJSONObject("players")
        for (color in listOf("black", "white")) players.getJSONObject(color).remove("accepted_stones")
    }

    private fun forgetUndo() = listOf("undo_requested", "undo_requested_by", "undo_requested_move_count").forEach(data::remove)
}
