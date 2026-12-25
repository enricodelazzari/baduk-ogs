package baduk.ogs

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

// What Baduk receives: see LINK.md. A null is written, unlike what JSONObject does by itself.

private fun json(vararg fields: Pair<String, Any?>) = JSONObject().apply { for ((name, value) in fields) put(name, value ?: JSONObject.NULL) }

private fun json(points: Collection<Point?>) = JSONArray(points.map { JSONArray(listOf(it?.x ?: -1, it?.y ?: -1)) })

private fun color(isBlack: Boolean?) = when (isBlack) {
    true -> "black"
    false -> "white"
    null -> null
}

fun accountJson(isSignedIn: Boolean, user: Player?) =
    json("signedIn" to isSignedIn, "canSignIn" to clientId.isNotEmpty(), "user" to user?.let(::json))

fun json(player: Player) = json("id" to player.id, "name" to player.name, "rank" to player.rank)

fun json(e: OgsException) = json("problem" to e.problem.name, "details" to e.details, "code" to e.code)

fun failureJson(e: OgsException) = json("error" to json(e))

private fun json(time: TimeRule, isPausedOnWeekends: Boolean) = json(
    "system" to time.system, "main" to time.main * 1000, "step" to time.step * 1000, "max" to time.max * 1000, "count" to time.count,
    "pausedOnWeekends" to isPausedOnWeekends,
)

private fun setup(game: OpenGame) = json("black" to json(game.blackSetup), "white" to json(game.whiteSetup))

private fun colors(game: OpenGame) = game.colors.joinToString("") { if (it) "b" else "w" }

fun overviewJson(games: List<OpenGame>, received: List<Challenge>, waiting: List<Challenge>, player: Player, rank: Int?) = json(
    "games" to JSONArray(games.map { summaryJson(it, player) }),
    "received" to challengesJson(received, player, rank),
    "waiting" to challengesJson(waiting, player, rank),
)

private fun summaryJson(game: OpenGame, player: Player) = json(
    "id" to game.id, "name" to game.name, "width" to game.width, "height" to game.height,
    "opponent" to json(game.opponentOf(player.id)), "userColor" to color(game.isBlack(player.id)),
    "isUserTurn" to game.isTurnOf(player.id), "isLive" to game.isLive, "moveNumber" to game.moves.size, "phase" to game.phase,
    "timeLeft" to if (game.phase == PLAY) game.timeLeft(game.isBlackToPlay, System.currentTimeMillis()) else null,
    "moves" to json(game.moves), "colors" to colors(game), "firstColor" to color(game.isBlackFirst), "setup" to setup(game),
)

/** Without those that cannot be understood. */
fun challengesJson(challenges: List<Challenge>, player: Player, rank: Int?) =
    JSONArray(challenges.mapNotNull { challenge -> challenge.terms?.let { json(challenge, it, player, rank) } })

private fun json(challenge: Challenge, terms: Terms, player: Player, rank: Int?) = json(
    "key" to challenge.key, "isDirect" to challenge.isDirect, "isOwn" to challenge.isFrom(player),
    "challenger" to json(challenge.challenger), "challenged" to challenge.challenged?.let(::json),
    "isLive" to terms.isLive, "width" to terms.width, "height" to terms.height, "ranked" to terms.isRanked, "rules" to terms.rules,
    "handicap" to terms.handicap, "komi" to terms.komi, "color" to color(challenge.isBlack(player)), "private" to terms.isPrivate,
    "analysisDisabled" to terms.isAnalysisDisabled, "canAccept" to (challenge.isFor(player) || challenge.isOpenTo(player, rank)),
    "time" to json(terms.time, terms.isPausedOnWeekends),
)

fun openChallengesJson(challenges: List<Challenge>, strange: List<String>, player: Player, rank: Int?) = json(
    "challenges" to challengesJson(challenges, player, rank), "notUnderstood" to strange.size, "details" to strange.firstOrNull(),
)

fun matchJson(state: String, gameId: Long, error: OgsException?) =
    json("state" to state, "gameId" to gameId, "error" to error?.let(::json))

fun connectionJson(state: LiveConnection.State, problem: OgsException?) = json(
    "state" to when (state) {
        LiveConnection.State.READY -> "connected"
        LiveConnection.State.GUEST -> "refused"
        else -> "connecting"
    },
    "error" to problem?.let(::json),
)

fun notificationsJson(watch: TurnWatch) = json("on" to watch.isOn, "permitted" to !watch.isBlocked, "chat" to watch.isChatOn)

fun sgfJson(sgf: ByteArray, endedAt: Long) = json("sgf" to sgf.decodeToString(), "endedAt" to endedAt)

fun acceptedJson(gameId: Long) = json("gameId" to gameId)

/** The [drift] is how far the clock of the phone is ahead of that of the site. */
fun gameJson(game: OpenGame, player: Player, drift: Long, isStale: Boolean, canCancel: Boolean, canUndo: Boolean, canChat: Boolean): JSONObject {
    val now = System.currentTimeMillis() - drift
    // Baduk uses the clock that all the apps of a phone share, and that nobody can change.
    fun moment(ofSite: Long) = SystemClock.elapsedRealtime() + ofSite - now
    val clock = game.clock?.let { clock ->
        val isRunning = game.phase == PLAY && clock.pausedAt == null && clock.startsBy == null && clock.hasLimit
        // While it stands still it says what is left now.
        fun side(isBlack: Boolean) = json(if (clock.pausedAt != null && clock.isBlack == isBlack) clock.at(now) else clock.of(isBlack))
        json(
            "running" to if (isRunning) color(clock.isBlack) else null,
            "since" to moment(if (isRunning) clock.since else now),
            "paused" to (clock.pausedAt != null), "startsBy" to if (game.phase == PLAY) clock.startsBy?.let(::moment) else null,
            "black" to side(true), "white" to side(false),
        )
    }
    return json(
        "id" to game.id, "name" to game.name, "width" to game.width, "height" to game.height,
        "black" to json(game.black), "white" to json(game.white), "userColor" to color(game.isBlack(player.id)),
        "rules" to game.rules, "ranked" to game.isRanked, "handicap" to game.handicap, "komi" to game.komi, "isLive" to game.isLive,
        "time" to json(game.time, game.isPausedOnWeekends), "setup" to setup(game), "firstColor" to color(game.isBlackFirst),
        "moves" to json(game.moves), "colors" to colors(game), "phase" to game.phase,
        "turn" to if (game.phase == PLAY) color(game.isBlackToPlay) else null, "clock" to clock,
        "undoRequestedAt" to game.undo?.moveNumber, "undoRequestedBy" to color(game.undo?.isBlack),
        "removed" to json(game.removed), "removedAcceptedBy" to JSONArray(game.acceptedBy.map { color(it.id == game.black.id) }),
        "removalEndsBy" to game.removalEndsBy?.let(::moment),
        "score" to game.score?.let {
            json("black" to it.black, "white" to it.white, "blackPoints" to json(it.blackPoints), "whitePoints" to json(it.whitePoints))
        },
        "canCancel" to canCancel, "canUndo" to canUndo, "canChat" to canChat,
        "result" to game.result?.let { json("winner" to color(it.isBlackWinner), "outcome" to it.outcome) }, "isStale" to isStale,
    )
}

private fun json(side: Side) = json("main" to side.main, "periods" to side.periods, "period" to side.period, "stones" to side.stones)

fun chatJson(game: OpenGame, news: ChatNews, player: Player) = json(
    "gameId" to game.id, "isWhole" to news.isWhole,
    "lines" to JSONArray(
        news.lines.map { line ->
            val isOwn = line.player.id == player.id
            json(
                "id" to line.id, "player" to json(line.player), "isOwn" to isOwn,
                "isOpponent" to (!isOwn && game.isBlack(player.id) != null && game.isBlack(line.player.id) != null),
                "text" to line.text, "at" to line.at, "moveNumber" to line.moveNumber, "kind" to line.kind,
            )
        },
    ),
    "removed" to JSONArray(news.removed),
)

/** What Baduk asks to do in a game. */
fun actOf(json: JSONObject): Act {
    fun points(name: String) = json.getJSONArray(name).let { all -> (0 until all.length()).map { pointOf(all.getJSONArray(it)) }.toSet() }
    return when (val kind = json.getString("kind")) {
        "move" -> Act.Move(json.getInt("moveNumber"), pointOf(json.getJSONArray("point")))
        "pass" -> Act.Move(json.getInt("moveNumber"), null)
        "resign" -> Act.Resign
        "cancel" -> Act.Cancel
        "requestUndo" -> Act.RequestUndo
        "acceptUndo" -> Act.AcceptUndo
        "cancelUndo" -> Act.CancelUndo
        "setRemoved" -> Act.SetRemoved(points("stones"), json.getBoolean("removed"))
        "acceptRemoved" -> Act.AcceptRemoved(points("stones"))
        "rejectRemoved" -> Act.RejectRemoved
        "chat" -> Act.Chat(json.getString("text"), if (json.isNull("moveNumber")) null else json.getInt("moveNumber"))
        else -> throw OgsException(Problem.MOVE_REFUSED, "Unknown kind: $kind")
    }
}

private fun pointOf(json: JSONArray) = Point(json.getInt(0), json.getInt(1)).also {
    if (it.x !in 0 until BoardSizes.last || it.y !in 0 until BoardSizes.last) throw OgsException(Problem.MOVE_REFUSED, "Outside the board")
}
