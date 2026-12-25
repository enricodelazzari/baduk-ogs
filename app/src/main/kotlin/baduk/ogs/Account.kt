package baduk.ogs

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.annotation.VisibleForTesting
import androidx.core.content.edit
import org.json.JSONException
import org.json.JSONObject
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val REDIRECT = "gobo://baduk-ogs/callback"
private const val FORM = "application/x-www-form-urlencoded"
private const val CHALLENGE_PAGES = 5
private const val DAY = 24 * 60 * 60 * 1000L

// The tests replace these three.
@VisibleForTesting
var clientId = BuildConfig.OGS_CLIENT_ID

@VisibleForTesting
var send: (Request) -> ByteArray = ::httpSend

@VisibleForTesting
var secretKey: () -> SecretKey = ::keystoreKey

/** Requests of the user go one after the other, also when they come from two screens. */
private val oneAtATime = Any()

/** The tokens change together, and never after a sign-out. */
private val storing = Any()

/**
 * The user of OGS who signed in, in the browser: OAuth 2 with a code and PKCE. The app never sees the password.
 * It keeps two tokens, encrypted, that let it act for the user until they sign out. The functions that ask
 * something to the site wait for the answer, and throw an [OgsException].
 */
class Account(context: Context) {

    private val settings = context.getSharedPreferences("account", Context.MODE_PRIVATE)

    val isSignedIn get() = load("session") != null

    // Signing in

    /** The page where the user signs in; [isForBaduk] when they come from there. Only its answer will be accepted, once. */
    fun startSignIn(isForBaduk: Boolean = false): Uri {
        val state = randomText()
        val verifier = randomText()
        save("signIn", JSONObject().put("state", state).put("verifier", verifier).put("isForBaduk", isForBaduk))
        return Uri.parse("$SITE/oauth2/authorize/").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT)
            .appendQueryParameter("scope", "read write")
            .appendQueryParameter("state", state)
            .appendQueryParameter("code_challenge", challengeOf(verifier))
            .appendQueryParameter("code_challenge_method", "S256")
            .build()
    }

    /** Any app can send an [answer]: returns whether it is the one that was expected. */
    fun receive(answer: Uri): Boolean {
        if (answer.scheme != "gobo" || answer.host != "baduk-ogs" || answer.path != "/callback") return false
        val signIn = load("signIn") ?: return false
        val state = answer.getQueryParameter("state") ?: return false
        if (signIn.has("answered") || !MessageDigest.isEqual(state.toByteArray(), signIn.getString("state").toByteArray())) return false
        signIn.put("answered", true).put("code", answer.getQueryParameter("code")).put("error", answer.getQueryParameter("error"))
        save("signIn", signIn)
        return true
    }

    val hasAnswer get() = load("signIn")?.has("answered") == true

    /** Exchanges the received code for the tokens, unless the user refused. Returns whether to go back to Baduk. */
    fun finishSignIn(): Boolean {
        val signIn = load("signIn") ?: return false
        val isForBaduk = signIn.optBoolean("isForBaduk")
        // A code can be used only once.
        settings.edit(commit = true) { remove("signIn") }
        val error = signIn.text("error")
        val code = signIn.text("code")
        if (error == "access_denied") return isForBaduk
        if (code.isEmpty()) throw OgsException(Problem.SIGN_IN_FAILED, error.take(200))
        synchronized(oneAtATime) {
            try {
                val tokens = askTokens(
                    "grant_type" to "authorization_code",
                    "code" to code,
                    "redirect_uri" to REDIRECT,
                    "code_verifier" to signIn.text("verifier"),
                )
                save("session", tokens)
            } catch (e: OgsException) {
                if (e.code in 400..499 && e.code != 429) throw OgsException(Problem.SIGN_IN_FAILED, e.details, e.code)
                throw e
            }
        }
        return isForBaduk
    }

    private fun askTokens(vararg fields: Pair<String, String>): JSONObject {
        val answer = send(Request("POST", "$SITE/oauth2/token/", type = FORM, body = form(*fields, "client_id" to clientId)))
        return parsing {
            val json = JSONObject(answer.decodeToString())
            val life = json.getLong("expires_in") * 1000
            JSONObject()
                .put("access", json.getString("access_token"))
                .put("refresh", json.getString("refresh_token"))
                .put("refreshAt", System.currentTimeMillis() + maxOf(life - 5 * DAY, life / 2))
        }
    }

    /** Forgets the tokens at once; returns what tells the site to forget them too. */
    fun signOut(): () -> Unit {
        val session = synchronized(storing) { load("session").also { forget() } }
        fun revoke() {
            if (session == null) return
            // With this token OGS also forgets the other one.
            val body = form("token" to session.text("refresh"), "client_id" to clientId)
            val _ = send(Request("POST", "$SITE/oauth2/revoke_token/", type = FORM, body = body))
        }
        return ::revoke
    }

    // What the user can do

    fun me(): Player {
        load("session")?.takeIf { it.has("id") }?.let { return Player(it.getLong("id"), it.text("name")) }
        val json = json(ask("GET", "/me/"))
        val player = parsing { Player(json.getLong("id"), json.text("username")) }
        synchronized(storing) {
            load("session")?.let { save("session", it.put("id", player.id).put("name", player.name)) }
        }
        return player
    }

    /** Who the user is for the socket. OGS answers as to a guest if it does not recognize them there. */
    fun liveIdentity(): LiveIdentity {
        val json = json(ask("GET", "/ui/config/"))
        val jwt = json.text("user_jwt").ifEmpty { throw OgsException(Problem.LIVE_UNAVAILABLE, "No user_jwt") }
        return LiveIdentity(me(), json.optJSONObject("user")?.optLong("id") ?: 0, jwt)
    }

    /** The numbers of the games in progress of [player]: those of correspondence, or also the live ones. */
    fun gamesInProgress(player: Player, withLive: Boolean): List<Long> {
        val ids = mutableListOf<Long>()
        var page = 1
        do {
            val answer = json(ask("GET", "/players/${player.id}/games/?ended__isnull=true&page_size=50&page=${page++}"))
            ids += answer.objects("results")
                .filter { (withLive || isCorrespondence(it)) && !it.optBoolean("rengo") && !isWaiting(it) }.map { it.optLong("id") }
        } while (!answer.isNull("next"))
        return ids.distinct()
    }

    private fun isCorrespondence(game: JSONObject) =
        parsing { JSONObject(game.text("time_control_parameters").ifEmpty { "{}" }) }.text("speed") == "correspondence"

    /** The game of a challenge that nobody has accepted yet. */
    private fun isWaiting(game: JSONObject) = game.has("started") && game.isNull("started")

    fun game(id: Long): GameRecord = GameRecord(gameDataOf(json(ask("GET", "/games/$id/"))))

    /** Plays at [point], or passes. */
    fun play(gameId: Long, point: Point?) {
        if (point == null) ask("POST", "/games/$gameId/pass/", "{}")
        else ask("POST", "/games/$gameId/move/", JSONObject().put("move", lettersOf(point)).toString())
    }

    /** Also of a private game. */
    fun sgf(gameId: Long): ByteArray = ask("GET", "/games/$gameId/sgf/").also(::checkSgf)

    fun findPlayer(name: String): Player = synchronized(oneAtATime) { ogs.findPlayer(name) }

    /** From 0, which is 30 kyu; null when it is not known. */
    fun rank(player: Player): Int? = parseRank(json(ask("GET", "/players/${player.id}/")))

    /** Those of [player] that anyone can accept. */
    fun ownOpenChallenges(player: Player): List<Challenge> =
        // In case the site does not listen to the filter.
        challenges("/challenges/?challenger=${player.id}&page_size=50", isDirect = false).first.filter { it.isFrom(player) }

    /** Those sent to the user, and by the user to someone. */
    fun directChallenges(): List<Challenge> = challenges("/me/challenges/?page_size=50", isDirect = true).first

    /** Those that anyone can accept. The site is not asked for more than some pages. */
    fun openChallenges(): OpenChallenges {
        val found = mutableListOf<Challenge>()
        for (page in 1..CHALLENGE_PAGES) {
            val (challenges, hasNext) = challenges("/challenges/?page_size=100&page=$page", isDirect = false)
            found += challenges
            if (!hasNext) break
        }
        val (strange, clear) = found.distinctBy { it.id }.partition { it.terms == null }
        return OpenChallenges(clear, strange.map { it.raw })
    }

    /** With whether there is another page. */
    private fun challenges(path: String, isDirect: Boolean): Pair<List<Challenge>, Boolean> {
        val answer = json(ask("GET", path))
        return answer.objects("results").mapNotNull { parseChallenge(it, isDirect) }.distinctBy { it.id } to !answer.isNull("next")
    }

    /** Sends a challenge to [opponent], or to anyone; returns its number, or 0 if the site does not say it. */
    fun challenge(game: NewGame, opponent: Player?): Long {
        val path = if (opponent == null) "/challenges/" else "/players/${opponent.id}/challenge/"
        return numberIn(ask("POST", path, game.json().toString()), "challenge")
    }

    /** Begins the game, and returns its number, or 0 when it is not known. */
    fun accept(challenge: Challenge): Long =
        numberIn(ask("POST", "${pathOf(challenge)}accept/", "{}"), "game").takeIf { it > 0 } ?: challenge.gameId

    /** Withdraws a challenge of the user, or declines one of somebody else. */
    fun remove(challenge: Challenge) {
        ask("DELETE", pathOf(challenge))
    }

    private fun pathOf(challenge: Challenge) = (if (challenge.isDirect) "/me/challenges/" else "/challenges/") + "${challenge.id}/"

    /** What the user wanted is done, even if the answer is strange. */
    private fun numberIn(answer: ByteArray, name: String): Long = try {
        numberOf(JSONObject(answer.decodeToString()), name)
    } catch (_: JSONException) {
        0
    }

    private fun json(answer: ByteArray) = parsing { JSONObject(answer.decodeToString()) }

    private fun ask(method: String, path: String, body: String? = null): ByteArray = synchronized(oneAtATime) {
        fun ask(session: JSONObject) =
            send(Request(method, "$SITE/api/v1$path", session.text("access"), body?.let { "application/json" }, body))

        var session = load("session") ?: throw OgsException(Problem.SIGNED_OUT)
        if (System.currentTimeMillis() >= session.optLong("refreshAt")) {
            session = try {
                refresh(session)
            } catch (e: OgsException) {
                if (e.problem == Problem.SIGNED_OUT) throw e
                // The old token may still be good. Not again at every request.
                session.put("refreshAt", System.currentTimeMillis() + DAY).also { replace(session, it) }
            }
        }
        try {
            ask(session)
        } catch (e: OgsException) {
            if (e.code != 401) throw e
            // The site did nothing: it can be asked again.
            session = refresh(session)
            try {
                ask(session)
            } catch (e: OgsException) {
                if (e.code != 401) throw e
                forget()
                throw OgsException(Problem.SIGNED_OUT, e.details)
            }
        }
    }

    private fun refresh(old: JSONObject): JSONObject {
        val new = try {
            askTokens("grant_type" to "refresh_token", "refresh_token" to old.text("refresh"))
        } catch (e: OgsException) {
            if (e.code != 400 && e.code != 401) throw e
            forget()
            throw OgsException(Problem.SIGNED_OUT, e.details)
        }
        if (old.has("id")) new.put("id", old.getLong("id")).put("name", old.text("name"))
        return new.also { replace(old, it) }
    }

    /** Unless the user signed out in the meantime. */
    private fun replace(old: JSONObject, new: JSONObject) = synchronized(storing) {
        if (load("session")?.text("access") != old.text("access")) throw OgsException(Problem.SIGNED_OUT)
        save("session", new)
    }

    private fun forget() = settings.edit(commit = true) {
        // By name, so that who listens to the changes knows, also on the older phones.
        remove("session")
        remove("signIn")
    }

    // Encrypted settings

    private fun save(name: String, value: JSONObject) {
        val text = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
            Base64.encodeToString(cipher.iv + cipher.doFinal(value.toString().toByteArray()), Base64.NO_WRAP)
        } catch (e: Exception) {
            // Many kinds, depending on the phone.
            throw OgsException(Problem.SIGN_IN_FAILED, e.javaClass.simpleName)
        }
        settings.edit(commit = true) { putString(name, text) }
    }

    /** What cannot be read is forgotten: the user signs in again. */
    private fun load(name: String): JSONObject? {
        val text = settings.getString(name, null) ?: return null
        return try {
            val bytes = Base64.decode(text, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            JSONObject(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString())
        } catch (_: Exception) {
            settings.edit(commit = true) { remove(name) }
            null
        }
    }
}

private const val IV_BYTES = 12

/** It never leaves the Keystore of Android. */
private fun keystoreKey(): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey("account", null) as SecretKey?)?.let { return it }
    val spec = KeyGenParameterSpec.Builder("account", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply { init(spec) }.generateKey()
}

private fun randomText() = base64Url(ByteArray(32).also(SecureRandom()::nextBytes))

/** See RFC 7636. */
fun challengeOf(verifier: String): String = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

private fun base64Url(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

private fun form(vararg fields: Pair<String, String>) =
    fields.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, "UTF-8")}" }

/** Where the browser comes back after signing in. The main screen does the rest. */
class SignInActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val answer = intent.data
        if (answer != null && Account(this).receive(answer)) startActivity(openMain(this))
        finish()
    }
}
