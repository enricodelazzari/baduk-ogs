package baduk.ogs

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccountTest {

    private val site = FakeAccountSite()
    private val context: Application = ApplicationProvider.getApplicationContext()

    /** As after the death of the process: nothing is only in memory. */
    private val account get() = Account(context)
    private val me = Player(7, "Me")

    private fun problemOf(action: () -> Unit) = assertThrows(OgsException::class.java, action).problem

    private fun callback(state: String?, rest: String = "code=good") =
        Uri.parse("gobo://baduk-ogs/callback?$rest" + if (state == null) "" else "&state=$state")

    private fun signIn() {
        val state = account.startSignIn().getQueryParameter("state")
        assertTrue(account.receive(callback(state)))
        account.finishSignIn()
        assertTrue(account.isSignedIn)
    }

    @Test
    fun provesThatItStartedTheSignIn() {
        // The example of RFC 7636.
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", challengeOf("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
        val page = account.startSignIn()
        assertEquals("https://online-go.com/oauth2/authorize/", page.buildUpon().clearQuery().toString())
        assertEquals("gobo://baduk-ogs/callback", page.getQueryParameter("redirect_uri"))
        assertEquals("read write", page.getQueryParameter("scope"))
        assertEquals("S256", page.getQueryParameter("code_challenge_method"))
        assertTrue(account.receive(callback(page.getQueryParameter("state"))))
        account.finishSignIn()
        val sent = site.fields(site.requests.single())
        assertEquals("authorization_code", sent["grant_type"])
        assertEquals("gobo://baduk-ogs/callback", sent["redirect_uri"])
        assertTrue(sent.getValue("code_verifier").length in 43..128)
        assertEquals(page.getQueryParameter("code_challenge"), challengeOf(sent.getValue("code_verifier")))
    }

    @Test
    fun acceptsOnlyTheAnswerItWaitsFor() {
        assertFalse(account.receive(callback("any")))
        val old = account.startSignIn().getQueryParameter("state")!!
        val state = account.startSignIn().getQueryParameter("state")!!
        assertNotEquals(old, state)
        for (wrong in listOf(callback(null), callback(""), callback("wrong"), callback(old), Uri.parse("gobo:callback?state=$state"),
            Uri.parse("gobo://other/callback?code=good&state=$state"), Uri.parse("gobo://baduk-ogs/callback/2?code=good&state=$state"))) {
            assertFalse("$wrong", account.receive(wrong))
        }
        assertFalse(account.hasAnswer)
        assertTrue(account.receive(callback(state)))
        // Once.
        assertFalse(account.receive(callback(state, "code=other")))
        account.finishSignIn()
        assertFalse(account.receive(callback(state)))
        assertEquals(1, site.requests.size)
    }

    @Test
    fun refusingIsNotAnError() {
        val state = account.startSignIn().getQueryParameter("state")
        assertTrue(account.receive(callback(state, "error=access_denied")))
        account.finishSignIn()
        assertFalse(account.isSignedIn)
        assertFalse(account.hasAnswer)

        for (bad in listOf("error=server_error", "code=bad", "x=1")) {
            assertTrue(account.receive(callback(account.startSignIn().getQueryParameter("state"), bad)))
            assertEquals(bad, Problem.SIGN_IN_FAILED, problemOf { account.finishSignIn() })
            assertFalse(account.isSignedIn)
        }
    }

    @Test
    fun theTokensAreEncrypted() {
        signIn()
        val settings = context.getSharedPreferences("account", Context.MODE_PRIVATE)
        assertEquals(setOf("session"), settings.all.keys)
        assertFalse("access" in settings.all.toString() || "refresh" in settings.all.toString())
        secretKey = { SecretKeySpec(ByteArray(32) { 6 }, "AES") }
        assertFalse(account.isSignedIn)
        assertTrue(settings.all.isEmpty())
    }

    @Test
    fun renewsTheTokensInTime() {
        signIn()
        account.me()
        assertEquals(1, site.asked().count { "token" in it })

        // The next one lasts so little that it is renewed at every request.
        site.life = 0
        site.accessToken = "revoked"
        assertEquals(emptyList<Long>(), account.gamesInProgress(me))
        assertEquals("access-3", site.requests.last().token)
        assertEquals(me, account.me())
        account.gamesInProgress(me)
        assertEquals("access-4", site.requests.last().token)

        // The site cannot renew it now, but the old one is still good: no insisting.
        site.surprises["POST /oauth2/token/"] = { throw site.error(503) }
        account.gamesInProgress(me)
        account.gamesInProgress(me)
        assertEquals(4, site.asked().count { "token" in it })
        assertTrue(account.isSignedIn)
    }

    @Test
    fun signsOutWhenTheSiteNoLongerAccepts() {
        signIn()
        site.accessToken = "revoked"
        site.surprises["POST /oauth2/token/"] = { throw OgsException(Problem.NO_CONNECTION) }
        assertEquals(Problem.NO_CONNECTION, problemOf { account.me() })
        assertTrue(account.isSignedIn)

        site.surprises.clear()
        site.refreshToken = "revoked"
        assertEquals(Problem.SIGNED_OUT, problemOf { account.me() })
        assertFalse(account.isSignedIn)
        val count = site.requests.size
        assertEquals(Problem.SIGNED_OUT, problemOf { account.me() })
        assertEquals(count, site.requests.size)

        // The new token is refused too: no endless circle.
        signIn()
        site.surprises["GET /api/v1/me/"] = { throw site.error(401) }
        assertEquals(Problem.SIGNED_OUT, problemOf { account.me() })
        assertEquals(2, site.asked().takeLast(3).count { it == "GET /api/v1/me/" })
        assertFalse(account.isSignedIn)
    }

    @Test
    fun signingOutForgetsEvenWithoutConnection() {
        signIn()
        site.surprises["POST /oauth2/revoke_token/"] = { throw OgsException(Problem.NO_CONNECTION) }
        val revoke = account.signOut()
        assertFalse(account.isSignedIn)
        assertThrows(OgsException::class.java) { revoke() }
        assertEquals(mapOf("token" to "refresh-2", "client_id" to "client"), site.fields(site.requests.last()))
        assertNull(site.requests.last().token)
    }

    @Test
    fun readsOnlyCorrespondenceGames() {
        signIn()
        repeat(51) { site.games += FakeAccountSite.FakeGame(100L + it, "Rival") }
        site.games += FakeAccountSite.FakeGame(1, "Live", speed = "live")
        site.games += FakeAccountSite.FakeGame(2, "Team", rengo = true)
        assertEquals((100L..150L).toList(), account.gamesInProgress(me))
    }

    @Test
    fun knowsTheTimeLeft() {
        fun game(clock: String, control: String, rest: String = "") = parseOpenGame(
            JSONObject(
                """{"id": 1, "players": {"black": {"id": 7, "username": "Me"}, "white": {"id": 8, "username": "Rival"}}, "gamedata":
                {"phase": "play", "width": 9, "height": 9, "moves": [], "time_control": $control, $rest
                "clock": {"current_player": 7, "last_move": 1000000, "expiration": 9000000, $clock}}}""",
            ),
            7,
        )
        val byoyomi = """"black_time": {"thinking_time": 1}, "white_time": {"thinking_time": 100, "periods": 3, "period_time": 50}"""
        val running = game(byoyomi, """{"system": "byoyomi"}""")
        assertEquals(7_000_000L, running.timeLeft(isBlack = true, now = 2_000_000))
        assertEquals(0L, running.timeLeft(isBlack = true, now = 10_000_000))
        assertEquals(250_000L, running.timeLeft(isBlack = false, now = 2_000_000))
        assertFalse(running.isPaused)
        // The pause stops the time; a move played in the pause gives the whole time to the other.
        assertEquals(6_000_000L, game(byoyomi, "{}", """"paused_since": 3000000,""").timeLeft(true, 8_000_000))
        val movedInPause = game(byoyomi, "{}", """"paused_since": 500000,""")
        assertTrue(movedInPause.isPaused)
        assertEquals(8_000_000L, movedInPause.timeLeft(true, 8_000_000))
        assertEquals(60_000L, game(""""black_time": 5, "white_time": 5""", """{"system": "simple", "per_move": 60}""").timeLeft(false, 0))
        assertNull(game(""""x": 1""", """{"system": "none"}""").timeLeft(true, 0))
    }

    @Test
    fun saysTheTimeInWords() {
        assertEquals("2 days, 3 hr", context.resources.duration(51 * HOUR + 59_000))
        assertEquals("3 hr, 5 min", context.resources.duration(3 * HOUR + 5 * 60_000))
        assertEquals("0 min", context.resources.duration(0))
    }

    private fun parse(data: String, board: List<String>) = parseOpenGame(
        JSONObject(
            """{"id": 1, "players": {"black": {"id": 7, "username": "Me"}, "white": {"id": 8, "username": "Rival"}},
            "gamedata": {"phase": "play", "clock": {}, $data}}""",
        ),
        7,
        JSONObject("""{"last_move": {"x": 0, "y": 1}, "board": [${board.joinToString { row -> row.toList().joinToString(",", "[", "]") }}]}"""),
    ).positions

    @Test
    fun findsTheEarlierPositions() {
        // White captures in the corner, then a pass; the board is not square.
        val moves = """"width": 3, "height": 2, "moves": [[0, 0, 5], [1, 0, 5, null, null], [2, 1, 5], [0, 1, 5], [-1, -1, 5]]"""
        val positions = parse(moves, listOf("020", "201"))
        assertEquals(6, positions.size)
        assertEquals(true, positions[1].board[Point(0, 0)])
        assertEquals(listOf(0, 1), positions.last().run { listOf(capturedByBlack, capturedByWhite) })
        assertTrue(positions.last().isPass)

        // Something was changed by hand: only the board of the site counts.
        val changed = parse(moves, listOf("020", "211")).single()
        assertEquals(true, changed.board[Point(1, 1)])
        assertEquals(Point(0, 1), changed.lastMove)
        assertNull(changed.capturedByBlack)
    }

    @Test
    fun placesTheHandicap() {
        val size = """"width": 3, "height": 3, "handicap": 2"""
        val free = parse("""$size, "free_handicap_placement": true, "moves": [[0,0,1],[1,1,1],[2,2,1]]""", listOf("100", "010", "002"))
        assertEquals(4, free.size)
        val fixed = """$size, "initial_state": {"black": "aabb", "white": ""}, "initial_player": "white", "moves": [[2,2,1]]"""
        assertEquals(2, parse(fixed, listOf("100", "010", "002")).size)
    }

    @Test
    fun writesTheMoves() {
        assertEquals("""{"move":"pd"}""", moveJson(Point(15, 3)))
        assertEquals("Q16", Point(15, 3).name(19))
        assertEquals("J1", Point(8, 8).name(9))
        signIn()
        site.games += FakeAccountSite.FakeGame(5, "Rival")
        account.play(5, Point(2, 3))
        assertEquals("""{"move":"cd"}""", site.requests.last().body)
        assertEquals("application/json", site.requests.last().type)
    }

    @Test
    fun strangeGamesAreErrors() {
        for (json in listOf("{}", """{"gamedata": null}""", """{"gamedata": {"clock": {}, "width": 99, "height": 9}}""")) {
            assertEquals(json, Problem.BAD_ANSWER, problemOf { parseOpenGame(JSONObject(json), 7) })
        }
    }
}
