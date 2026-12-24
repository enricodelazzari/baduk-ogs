package baduk.ogs

/** An invented online-go.com: the tests never use the network. */
class FakeSite {

    /** By address, without the part that is always the same. */
    val answers = mutableMapOf<String, () -> String>()
    val requests = mutableListOf<String>()

    val ogs = Ogs { url ->
        val path = url.removePrefix("https://online-go.com/api/v1/")
        synchronized(requests) { requests += path }
        val answer = answers[path] ?: throw OgsException(Problem.BAD_ANSWER, "HTTP 404")
        answer().toByteArray()
    }

    fun page(playerId: Long, number: Int, hasNext: Boolean = false, vararg games: String) {
        answers["players/$playerId/games/?page_size=50&ordering=-ended&ended__isnull=false&annulled=false&page=$number"] =
            { """{"count": 1, "next": ${if (hasNext) "\"https://example.com/\"" else "null"}, "results": [${games.joinToString()}]}""" }
    }

    fun sgf(gameId: Long) {
        answers["games/$gameId/sgf/"] = { sgfOf(gameId) }
    }

    fun sgfOf(gameId: Long) = "(;FF[4]GM[1]SZ[19]PC[OGS: https://online-go.com/game/$gameId];B[pd])"
}

/** Player 7, called Me, against [opponent]. */
fun gameJson(
    id: Long,
    opponent: String = "Rival",
    isBlack: Boolean = true,
    isWon: Boolean? = true,
    outcome: String = "Resignation",
    size: Int = 19,
    height: Int = size,
    ended: String? = "2026-03-05T12:20:12.986679Z",
): String {
    val me = """{"id": 7, "username": "Me"}"""
    val rival = """{"id": 8, "username": "$opponent"}"""
    return """{"id": $id, "width": $size, "height": $height, "outcome": "$outcome", "rengo": false,
        "players": {"black": ${if (isBlack) me else rival}, "white": ${if (isBlack) rival else me}},
        "black_lost": ${isWon != null && isWon != isBlack}, "white_lost": ${isWon != null && isWon == isBlack},
        "ended": ${ended?.let { "\"$it\"" }}}"""
}
