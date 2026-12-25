package baduk.ogs

import androidx.annotation.StringRes
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.format.DateTimeParseException

/** The [rank] starts from 0, which is 30 kyu; null when it is not known. */
data class Player(val id: Long, val name: String, val rank: Int? = null)

/** A finished game, as its player sees it. */
data class Game(
    val id: Long,
    val opponent: String,
    val isBlack: Boolean,
    val size: Int,
    /** In milliseconds. */
    val endedAt: Long,
    /** How it ended, in the words of OGS. */
    val outcome: String,
    /** Null when nobody won. */
    val isWon: Boolean?,
)

class GamePage(val games: List<Game>, val hasNext: Boolean)

/** What can go wrong, in words for the user where this app shows it. Baduk knows the names: see LINK.md. */
enum class Problem(@param:StringRes val message: Int = R.string.bad_answer) {
    NO_PLAYER(R.string.no_player),
    NO_CONNECTION(R.string.no_connection),
    BAD_ANSWER,
    TOO_MANY_REQUESTS(R.string.too_many_requests),
    SIGN_IN_FAILED(R.string.sign_in_failed),
    SIGNED_OUT(R.string.signed_out),

    /** Something was sent, but it is not known whether it was received. */
    NO_ANSWER,
    MOVE_REFUSED,

    /** Like the next one but for challenges, it can be sent again. */
    MOVE_NOT_RECEIVED,
    CHALLENGE_NOT_RECEIVED,
    CHALLENGE_REFUSED,
    CHAT_REFUSED,
    CHALLENGE_TAKEN,
    YOURSELF,

    /** OGS does not recognize the user for live games. */
    LIVE_UNAVAILABLE,

    /** Its SGF is not given: OGS forbids computer help. */
    NOT_FINISHED,
}

/** The [details] are technical, and not translated; [code] is what the site answered, or 0. */
class OgsException(val problem: Problem, val details: String? = null, val code: Int = 0) : IOException(details ?: problem.name)

/** The few things this app asks to online-go.com, all public. [get] returns what is at an address. */
class Ogs(private val get: (String) -> ByteArray = ::httpGet) {

    /** The player called [name], in capitals or not. */
    fun findPlayer(name: String): Player {
        val encoded = URLEncoder.encode(name, "UTF-8")
        // The first search is exact; the second one also finds longer names.
        for (filter in listOf("username", "username__istartswith")) {
            val players = json("$API/players/?$filter=$encoded").objects("results")
            val player = players.firstOrNull { it.text("username").equals(name, ignoreCase = true) } ?: continue
            return Player(parsing { player.getLong("id") }, player.text("username"))
        }
        throw OgsException(Problem.NO_PLAYER)
    }

    /** The finished games of [player], the latest first; [page] starts from 1. */
    fun games(player: Player, page: Int): GamePage {
        val answer = json(
            "$API/players/${player.id}/games/" +
                "?page_size=50&ordering=-ended&ended__isnull=false&annulled=false&page=$page",
        )
        return GamePage(answer.objects("results").mapNotNull { parseGame(it, player.id) }, hasNext = !answer.isNull("next"))
    }

    fun sgf(gameId: Long): ByteArray = get("$API/games/$gameId/sgf/").also(::checkSgf)

    private fun json(url: String): JSONObject = get(url).let { parsing { JSONObject(it.decodeToString()) } }
}

fun checkSgf(sgf: ByteArray) {
    // For example a page that says that the site is closed.
    if (!sgf.decodeToString().trimStart('\uFEFF', ' ', '\r', '\n', '\t').startsWith("(")) {
        throw OgsException(Problem.BAD_ANSWER, "Not an SGF")
    }
}

/** The games to be left out are null: those not finished, not square, or in which the player is not one of the two. */
fun parseGame(json: JSONObject, playerId: Long): Game? {
    val players = json.optJSONObject("players") ?: return null
    val black = players.optJSONObject("black") ?: return null
    val white = players.optJSONObject("white") ?: return null
    val isBlack = when (playerId) {
        black.optLong("id") -> true
        white.optLong("id") -> false
        else -> return null
    }
    val id = json.optLong("id")
    val size = json.optInt("width")
    val endedAt = try {
        Instant.parse(json.text("ended")).toEpochMilli()
    } catch (_: DateTimeParseException) {
        return null
    }
    if (id <= 0 || size <= 0 || size != json.optInt("height")) return null
    val blackLost = json.optBoolean("black_lost")
    val whiteLost = json.optBoolean("white_lost")
    return Game(
        id,
        opponent = (if (isBlack) white else black).text("username").ifEmpty { "?" },
        isBlack,
        size,
        endedAt,
        outcome = json.text("outcome"),
        isWon = if (blackLost == whiteLost) null else if (isBlack) whiteLost else blackLost,
    )
}

/** Unlike optString, which writes a missing value as "null". */
fun JSONObject.text(name: String): String = if (isNull(name)) "" else optString(name).trim()

fun JSONObject.objects(name: String): List<JSONObject> = parsing {
    val array = getJSONArray(name)
    (0 until array.length()).mapNotNull(array::optJSONObject)
}

fun <T> parsing(parse: () -> T): T = try {
    parse()
} catch (e: JSONException) {
    throw OgsException(Problem.BAD_ANSWER, e.message)
}

/** Says the name of the app to the site, but nothing about the user. */
fun httpGet(url: String): ByteArray = httpSend(Request("GET", url))

/** The [body] is of the given [type]; the [token] says who the user is. */
class Request(val method: String, val url: String, val token: String? = null, val type: String? = null, val body: String? = null)

/** Never asks twice, and never sends a token or a body to another address. */
fun httpSend(request: Request): ByteArray {
    val isPublic = request.token == null && request.body == null
    var isSent = false
    try {
        val connection = URL(request.url).openConnection() as HttpURLConnection
        connection.requestMethod = request.method
        connection.connectTimeout = TIMEOUT_MILLIS
        connection.readTimeout = TIMEOUT_MILLIS
        connection.instanceFollowRedirects = isPublic
        connection.setRequestProperty("User-Agent", USER_AGENT)
        request.token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        val body = request.body?.toByteArray()
        if (body != null) {
            connection.setRequestProperty("Content-Type", request.type)
            connection.doOutput = true
            // With a known length Android does not send it again by itself when the connection falls.
            connection.setFixedLengthStreamingMode(body.size)
        }
        if (request.method != "GET") {
            connection.connect()
            isSent = true
        }
        if (body != null) connection.outputStream.use { it.write(body) }
        val code = connection.responseCode
        if (code !in 200..299) {
            val reason = if (isPublic) null else reasonOf(connection)
            connection.disconnect()
            val problem = if (code == 429) Problem.TOO_MANY_REQUESTS else Problem.BAD_ANSWER
            throw OgsException(problem, listOfNotNull("HTTP $code", reason).joinToString(" · "), code)
        }
        return connection.inputStream.use(::readAll)
    } catch (e: OgsException) {
        throw e
    } catch (e: IOException) {
        throw OgsException(if (isSent) Problem.NO_ANSWER else Problem.NO_CONNECTION, e.message)
    }
}

/** Why the site refused a request, in its own words. */
private fun reasonOf(connection: HttpURLConnection): String? = try {
    val json = JSONObject(connection.errorStream.use(::readAll).decodeToString())
    // Or, when the fault is of some fields, their names and what is wrong.
    json.text("error").ifEmpty { json.text("detail") }.ifEmpty { json.toString() }.take(200)
} catch (_: Exception) {
    null
}

private fun readAll(input: InputStream): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return output.toByteArray()
        output.write(buffer, 0, count)
        if (output.size() > MAX_BYTES) throw OgsException(Problem.BAD_ANSWER, "The answer is too long")
    }
}

const val SITE = "https://online-go.com"
const val USER_AGENT = "Baduk-OGS/${BuildConfig.VERSION_NAME}"
private const val API = "$SITE/api/v1"
private const val TIMEOUT_MILLIS = 20_000
const val MAX_BYTES = 2 * 1024 * 1024
