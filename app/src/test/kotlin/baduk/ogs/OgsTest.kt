package baduk.ogs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Instant
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OgsTest {

    private val site = FakeSite()
    private val me = Player(7, "Me")

    private fun problemOf(action: () -> Unit) = assertThrows(OgsException::class.java, action).problem

    @Test
    fun findsThePlayerWithTheSameName() {
        site.answers["players/?username=Me"] = { """{"results": [{"id": 7, "username": "Me"}]}""" }
        assertEquals(me, site.ogs.findPlayer("Me"))
        assertEquals(1, site.requests.size)
    }

    @Test
    fun ignoresTheCaseButNotTheRestOfTheName() {
        site.answers["players/?username=ME"] = { """{"results": []}""" }
        site.answers["players/?username__istartswith=ME"] =
            { """{"results": [{"id": 9, "username": "Me too"}, {"id": 7, "username": "Me"}]}""" }
        assertEquals(me, site.ogs.findPlayer("ME"))

        site.answers["players/?username=m"] = { """{"results": []}""" }
        site.answers["players/?username__istartswith=m"] = { """{"results": [{"id": 7, "username": "Me"}]}""" }
        assertEquals(Problem.NO_PLAYER, problemOf { site.ogs.findPlayer("m") })
    }

    @Test
    fun namesCanHaveAnyCharacter() {
        site.answers["players/?username=a%26b%3D+%E5%9B%B2"] = { """{"results": [{"id": 3, "username": "a&b= 囲"}]}""" }
        assertEquals(3L, site.ogs.findPlayer("a&b= 囲").id)
    }

    @Test
    fun readsTheGames() {
        site.page(7, 1, true, gameJson(1), gameJson(2, "Other", isBlack = false, isWon = false, outcome = "6.5 points", size = 9))
        val page = site.ogs.games(me, 1)
        val ended = Instant.parse("2026-03-05T12:20:12.986Z").toEpochMilli()
        assertTrue(page.hasNext)
        assertEquals(
            listOf(
                Game(1, "Rival", true, 19, ended, "Resignation", true),
                Game(2, "Other", false, 9, ended, "6.5 points", false),
            ),
            page.games,
        )
        site.page(7, 2)
        assertFalse(site.ogs.games(me, 2).hasNext)
    }

    /** Never those not finished: OGS forbids any help in them. */
    @Test
    fun leavesOutTheGamesThatBadukCannotHave() {
        val rengo = """{"id": 4, "width": 19, "height": 19, "rengo": true, "ended": "2026-03-05T12:20:12Z",
            "players": {"black": {"id": 1, "username": "A"}, "white": null}, "outcome": "Timeout"}"""
        site.page(7, 1, false, gameJson(1, ended = null), gameJson(2, height = 13), gameJson(3, ended = "soon"), rengo, "{}", "null", gameJson(5))
        assertEquals(listOf(5L), site.ogs.games(me, 1).games.map { it.id })
    }

    @Test
    fun missingTextsAreNotTheWordNull() {
        val game = gameJson(1).replace("\"Rival\"", "null").replace("\"Resignation\"", "null")
        site.page(7, 1, false, game)
        assertEquals(listOf("?" to ""), site.ogs.games(me, 1).games.map { it.opponent to it.outcome })
    }

    @Test
    fun strangeAnswersAreErrors() {
        for (answer in listOf("", "<html>", "[]", "{}", """{"results": null}""")) {
            site.answers["players/?username=Me"] = { answer }
            assertEquals(answer, Problem.BAD_ANSWER, problemOf { site.ogs.findPlayer("Me") })
        }
        site.answers["games/1/sgf/"] = { "<html>" }
        assertEquals(Problem.BAD_ANSWER, problemOf { site.ogs.sgf(1) })
        site.answers["games/1/sgf/"] = { "\n(;FF[4])" }
        assertEquals("\n(;FF[4])", site.ogs.sgf(1).decodeToString())
    }

    /** A server in this computer that answers once; returns what [httpGet] asked. */
    private fun serve(status: String, body: ByteArray, action: (String) -> Unit): String {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            var request = ""
            val answering = thread {
                server.accept().use { socket ->
                    val reader = socket.getInputStream().bufferedReader()
                    request = generateSequence { reader.readLine().ifEmpty { null } }.joinToString("\n")
                    try {
                        socket.getOutputStream().run {
                            write("HTTP/1.1 $status\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(body)
                            flush()
                        }
                    } catch (_: IOException) {
                        // The app stopped listening, because the answer is too long.
                    }
                }
            }
            action("http://127.0.0.1:${server.localPort}/")
            answering.join()
            return request
        }
    }

    @Test
    fun saysOnlyTheNameOfTheAppToTheSite() {
        val request = serve("200 OK", "hello".toByteArray()) { assertEquals("hello", httpGet(it).decodeToString()) }
        assertTrue(request, "User-Agent: Baduk-OGS/${BuildConfig.VERSION_NAME}" in request.lines())
    }

    @Test
    fun tellsTheProblemsApart() {
        serve("429 Too Many Requests", ByteArray(0)) { assertEquals(Problem.TOO_MANY_REQUESTS, problemOf { httpGet(it) }) }
        serve("500 Error", ByteArray(0)) { assertEquals(Problem.BAD_ANSWER, problemOf { httpGet(it) }) }
        serve("200 OK", ByteArray(MAX_BYTES)) { assertEquals(MAX_BYTES, httpGet(it).size) }
        serve("200 OK", ByteArray(MAX_BYTES + 1)) { assertEquals(Problem.BAD_ANSWER, problemOf { httpGet(it) }) }
        val closedPort = ServerSocket(0).use { it.localPort }
        assertEquals(Problem.NO_CONNECTION, problemOf { httpGet("http://127.0.0.1:$closedPort/") })
    }
}
