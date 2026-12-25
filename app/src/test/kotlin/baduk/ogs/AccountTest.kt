package baduk.ogs

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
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
        assertEquals(emptyList<Long>(), account.gamesInProgress(me, withLive = false))
        assertEquals("access-3", site.requests.last().token)
        assertEquals(me, account.me())
        account.gamesInProgress(me, withLive = false)
        assertEquals("access-4", site.requests.last().token)

        // The site cannot renew it now, but the old one is still good: no insisting.
        site.surprises["POST /oauth2/token/"] = { throw site.error(503) }
        account.gamesInProgress(me, withLive = false)
        account.gamesInProgress(me, withLive = false)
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
    fun readsTheGames() {
        signIn()
        repeat(51) { site.games += FakeAccountSite.FakeGame(100L + it, "Rival") }
        site.games += FakeAccountSite.FakeGame(1, "Live", speed = "live")
        site.games += FakeAccountSite.FakeGame(2, "Team", rengo = true)
        assertEquals((100L..150L).toList(), account.gamesInProgress(me, withLive = false))
        assertEquals((100L..150L).toList() + 1, account.gamesInProgress(me, withLive = true))
    }

    @Test
    fun saysTheTimeInWords() {
        assertEquals("2 days, 3 hr", context.resources.duration(51 * HOUR + 59_000))
        assertEquals("3 hr, 5 min", context.resources.duration(3 * HOUR + 5 * 60_000))
        assertEquals("0 min", context.resources.duration(0))
    }
}
