package baduk.ogs

import org.json.JSONException
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.floor

const val AUTOMATIC = "automatic"

/** The longest time that the clock of a game can have. */
private const val MOST_DAYS = 28

/** How far the ranks of the two players of a ranked game can be. */
private const val RANKED_DISTANCE = 9

/** With a larger deviation OGS itself does not consider a rank known. */
private const val UNKNOWN_RANK_DEVIATION = 160.0

/** What the user chooses for a new correspondence game. */
data class NewGame(
    val size: Int = 19,
    /** For each move. */
    val days: Int = 1,
    val isRanked: Boolean = false,
    /** Of the user: [AUTOMATIC], "black" or "white". */
    val color: String = AUTOMATIC,
    val rules: String = "japanese",
) {
    /** What goes to the site: without some of these fields it answers with an error. */
    fun json(): JSONObject {
        val time = JSONObject().put("system", "fischer").put("time_control", "fischer").put("speed", "correspondence")
            .put("initial_time", daysToSeconds(3)).put("time_increment", daysToSeconds(1)).put("max_time", daysToSeconds(7))
            .put("pause_on_weekends", true)
        val game = JSONObject()
            .put("name", if (isRanked) "Ranked match" else "Friendly match")
            .put("rules", rules).put("ranked", isRanked).put("width", size).put("height", size)
            .put("handicap", if (isRanked) AUTOMATIC_HANDICAP else 0)
            .put("komi_auto", "automatic").put("komi", JSONObject.NULL)
            .put("disable_analysis", false).put("initial_state", JSONObject.NULL).put("private", false)
            .put("time_control", "fischer").put("time_control_parameters", time).put("pause_on_weekends", true)
        return JSONObject().put("initialized", false).put("min_ranking", -1000).put("max_ranking", 1000)
            .put("challenger_color", if (isRanked) AUTOMATIC else color).put("aga_ranked", false).put("game", game)
    }

    /** The clock begins with the time of some moves, and never has more than that of some others. */
    private fun daysToSeconds(moves: Int) = minOf(moves * days, MOST_DAYS) * 24 * 60 * 60
}

private const val AUTOMATIC_HANDICAP = -1

/** The times are in seconds; what a [system] does not use is 0. */
class TimeRule(val system: String, val main: Long = 0, val step: Long = 0, val max: Long = 0, val count: Int = 0)

/** What the players agree on. */
class Terms(
    val width: Int,
    val height: Int,
    val time: TimeRule,
    /** Or it goes on for days. */
    val isLive: Boolean,
    val isPausedOnWeekends: Boolean,
    val isRanked: Boolean,
    val rules: String,
    /** Null when OGS decides it. */
    val handicap: Int?,
    /** Null when OGS decides it. */
    val komi: Double?,
    val isPrivate: Boolean,
    val isAnalysisDisabled: Boolean,
)

/** The proposal of a game, not accepted yet: a direct one is for a certain player. */
class Challenge(
    val id: Long,
    val isDirect: Boolean,
    val challenger: Player,
    val challenged: Player?,
    private val challengerColor: String,
    val minRank: Int,
    val maxRank: Int,
    /** The game that begins when it is accepted, or 0 when it is not known. */
    val gameId: Long,
    /** Null when they cannot be understood; [raw] is for who wants to know why. */
    val terms: Terms?,
    val raw: String,
) {
    /** The two kinds have separate numbers. */
    val key get() = (if (isDirect) "direct-" else "open-") + id

    fun isFrom(player: Player) =
        challenger.id == player.id || challenger.id == 0L && challenger.name.equals(player.name, ignoreCase = true)

    /** Whether [player] can answer; nobody accepts what this app cannot explain. */
    fun isFor(player: Player) = isDirect && terms != null && !isFrom(player) && challenged.let { it == null || it.id == player.id }

    /** Whether [player] can accept it as anyone else; their [rank] is null when it is not known. */
    fun isOpenTo(player: Player, rank: Int?): Boolean {
        if (isDirect || terms == null || isFrom(player)) return false
        if (rank == null) return true
        val isFar = terms.isRanked && challenger.rank != null && abs(rank - challenger.rank) > RANKED_DISTANCE
        return rank in minRank..maxRank && !isFar
    }

    /** Whether the color of [player] would be black, or null when OGS decides it. */
    fun isBlack(player: Player): Boolean? = when (challengerColor) {
        "black" -> isFrom(player)
        "white" -> !isFrom(player)
        else -> null
    }
}

/**
 * Reads a challenge. Null for those to leave out: without a number, or known to be for a game that this app
 * cannot play, in teams.
 */
fun parseChallenge(json: JSONObject, isDirect: Boolean): Challenge? {
    val id = json.optLong("id")
    if (id <= 0) return null
    val game = json.optJSONObject("game")
    val time = game?.let(::timeParameters)
    if (game?.optBoolean("rengo") == true) return null
    return Challenge(
        id,
        isDirect,
        challenger = parsePlayer(json, "challenger") ?: Player(0, "?"),
        challenged = parsePlayer(json, "challenged"),
        challengerColor = json.text("challenger_color"),
        minRank = json.optInt("min_ranking", -1000),
        maxRank = json.optInt("max_ranking", 1000),
        gameId = numberOf(json, "game"),
        terms = if (game == null || time == null) null else parseTerms(game, time),
        raw = json.toString().take(300),
    )
}

/** Reads a challenge of the socket, which has the same things under other names. */
fun parseSeek(json: JSONObject): Challenge? {
    val challenger = JSONObject().put("id", json.opt("user_id")).put("username", json.opt("username")).put("ranking", json.opt("rank"))
    val game = JSONObject(json.toString()).put("id", json.opt("game_id"))
    val challenge = JSONObject().put("id", json.opt("challenge_id")).put("challenger", challenger).put("game", game)
        .put("challenger_color", json.opt("challenger_color")).put("min_ranking", json.opt("min_rank")).put("max_ranking", json.opt("max_rank"))
    return parseChallenge(challenge, isDirect = false)
}

/** An object, or a text with one inside. */
private fun timeParameters(game: JSONObject): JSONObject? = game.optJSONObject("time_control_parameters") ?: try {
    JSONObject(game.text("time_control_parameters"))
} catch (_: JSONException) {
    null
}

private fun parseTerms(game: JSONObject, parameters: JSONObject): Terms? {
    val width = game.optInt("width")
    val height = game.optInt("height")
    if (width !in BoardSizes || height !in BoardSizes) return null
    // Not knowing the speed is like not understanding the rest.
    val speed = parameters.text("speed").ifEmpty { return null }
    val handicap = game.optInt("handicap")
    return Terms(
        width,
        height,
        time = parseTimeRule(parameters) ?: return null,
        isLive = speed != "correspondence",
        isPausedOnWeekends = parameters.optBoolean("pause_on_weekends") || game.optBoolean("pause_on_weekends"),
        isRanked = game.optBoolean("ranked"),
        rules = game.text("rules"),
        handicap = handicap.takeIf { it >= 0 },
        komi = game.optDouble("komi").takeUnless { it.isNaN() },
        isPrivate = game.optBoolean("private"),
        isAnalysisDisabled = game.optBoolean("disable_analysis"),
    )
}

fun parseTimeRule(json: JSONObject): TimeRule? {
    fun time(name: String) = json.optLong(name)
    val system = json.text("system").ifEmpty { json.text("time_control") }
    val rule = when (system) {
        "fischer" -> TimeRule(system, time("initial_time"), time("time_increment"), time("max_time"))
        "byoyomi" -> TimeRule(system, time("main_time"), time("period_time"), count = json.optInt("periods"))
        "canadian" -> TimeRule(system, time("main_time"), time("period_time"), count = json.optInt("stones_per_period"))
        "simple" -> TimeRule(system, step = time("per_move"))
        "absolute" -> TimeRule(system, time("total_time"))
        "none" -> return TimeRule(system)
        else -> return null
    }
    val isClear = when (system) {
        "absolute" -> rule.main > 0
        "byoyomi", "canadian" -> rule.step > 0 && rule.count > 0
        else -> rule.step > 0
    }
    return rule.takeIf { isClear && it.main >= 0 && it.max >= 0 }
}

/** An object, or only its number or its name. */
private fun parsePlayer(json: JSONObject, name: String): Player? {
    json.optJSONObject(name)?.let { return parsePlayer(it) }
    val text = json.text(name).ifEmpty { return null }
    return text.toLongOrNull()?.let { Player(it, "?") } ?: Player(0, text)
}

fun parsePlayer(json: JSONObject) = Player(json.optLong("id"), json.text("username").ifEmpty { "?" }, parseRank(json))

/** The [name]d thing is an object with an id, or the id itself; 0 when it is not there. */
fun numberOf(json: JSONObject, name: String): Long = json.optJSONObject(name)?.optLong("id") ?: json.optLong(name)

/** The rank of [player], or null when it is not known, also by OGS. */
fun parseRank(player: JSONObject): Int? {
    val deviation = player.optJSONObject("ratings")?.optJSONObject("overall")?.optDouble("deviation") ?: 0.0
    // The socket and the REST API do not agree on the name.
    return player.optDouble(if (player.has("rank")) "rank" else "ranking")
        .takeUnless { it.isNaN() || deviation >= UNKNOWN_RANK_DEVIATION }?.let { floor(it).toInt().coerceAtLeast(0) }
}
