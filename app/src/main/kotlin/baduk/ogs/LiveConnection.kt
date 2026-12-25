package baduk.ogs

import androidx.annotation.VisibleForTesting
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext

/** An open WebSocket. */
interface Wire {
    /** Returns false when it is already closed. */
    fun send(text: String): Boolean
    fun close()
}

/** What a [Wire] tells, on any thread. */
class WireEvents(val onOpen: () -> Unit, val onText: (String) -> Unit, val onClosed: (reason: String) -> Unit)

/** The tests put an invented site here. */
@VisibleForTesting
var openWire: (url: String, WireEvents) -> Wire = ::openWebSocket

const val SOCKET = "wss://online-go.com/socket"

private const val PING_MILLIS = 10_000L
private const val HURRIED_PING_MILLIS = 4_000L
private const val OPEN_MILLIS = 20_000L
private const val LONGEST_WAIT_MILLIS = 30_000L

/** Who the user is for the socket: the [jwt] is a secret, only kept in memory. */
class LiveIdentity(val player: Player, val userId: Long, val jwt: String)

/**
 * The connection with OGS for what happens now. Once open it stays, and is made again when it falls. Everything here,
 * also what it calls, is on the single thread of [scope].
 */
class LiveConnection(
    private val scope: CoroutineScope,
    private val identify: () -> LiveIdentity,
    private val io: CoroutineContext = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class State {
        CLOSED,
        CONNECTING,

        /** Connected, but OGS does not know the user: only what is public arrives. */
        GUEST,
        READY,
    }

    interface Listener {
        fun onState(state: State) {}
        fun onEvent(name: String, data: Any?) {}
    }

    private class Lost(reason: String) : Exception(reason)

    private val listeners = mutableListOf<Listener>()
    private var job: Job? = null
    private var wire: Wire? = null
    private var identity: LiveIdentity? = null
    private var incoming = Channel<Any>(Channel.UNLIMITED)
    private val hurried = Channel<Unit>(Channel.CONFLATED)
    private val answers = mutableMapOf<Int, (JSONArray) -> Unit>()
    private var lastId = 0
    private var isAnswered = false

    private val states = MutableStateFlow(State.CLOSED)
    val state get() = states.value

    /** Goes up at each new connection. */
    var number = 0
        private set

    /** Why it is not connected, or not as the user; null when all is well. */
    var problem: OgsException? = null
        private set

    val isConnected get() = state == State.GUEST || state == State.READY

    /** How far the clock of the phone is ahead of that of the site, in milliseconds. */
    var drift = 0L
        private set
    var latency = 0L
        private set

    fun add(listener: Listener) {
        listeners += listener
        if (state != State.CLOSED) listener.onState(state)
    }

    fun remove(listener: Listener) {
        listeners -= listener
    }

    fun open() {
        if (job != null) return
        problem = null
        change(State.CONNECTING)
        job = scope.launch { stay() }
    }

    /** As [open], but if OGS did not know the user it asks again. */
    fun retry() {
        if (state == State.GUEST) close()
        open()
    }

    /** Waits until it is clear whether OGS knows the user, at most for [millis]; returns the [state]. */
    suspend fun await(millis: Long): State = withTimeoutOrNull(millis) { states.first { it != State.CONNECTING } } ?: state

    fun close() {
        job?.cancel()
        job = null
        wire?.close()
        wire = null
        answers.clear()
        change(State.CLOSED)
    }

    /** For another user, or none. */
    fun forget() {
        close()
        identity = null
    }

    /** The network may have changed: tries now, or checks that the connection is still alive. */
    fun hurry() {
        hurried.trySend(Unit)
    }

    /** Something did not get its answer: only a new connection tells what happened. */
    fun restart() {
        incoming.trySend(Lost("No answer"))
    }

    /** Returns whether it was sent; [onAnswer], if it comes, gets what the site says of it, and the error or null. */
    fun send(name: String, data: Any?, onAnswer: ((answer: Any?, error: String?) -> Unit)? = null): Boolean {
        val wire = wire?.takeIf { isConnected } ?: return false
        return wire.write(name, data, onAnswer)
    }

    private fun Wire.write(name: String, data: Any?, onAnswer: ((Any?, String?) -> Unit)? = null): Boolean {
        val message = JSONArray().put(name).put(data ?: JSONObject())
        if (onAnswer != null) {
            val id = ++lastId
            message.put(id)
            answers[id] = { answer -> onAnswer(answer.opt(1).orNull(), answer.opt(2).orNull()?.let(::errorText)) }
        }
        return send(message.toString())
    }

    private suspend fun stay() {
        var wait = 1000L
        while (true) {
            try {
                connect { wait = 1000L }
            } catch (e: OgsException) {
                problem = e
                // Only signing in again helps.
                if (e.problem == Problem.SIGNED_OUT) {
                    job = null
                    identity = null
                    return change(State.CLOSED)
                }
            } catch (e: Lost) {
                problem = OgsException(Problem.NO_CONNECTION, e.message)
            }
            // Also when it already was: now it is known why.
            states.value = State.CONNECTING
            tell { onState(State.CONNECTING) }
            withTimeoutOrNull(wait) { hurried.receive() }
            wait = (wait * 2).coerceAtMost(LONGEST_WAIT_MILLIS)
        }
    }

    /** Ends only with an exception. */
    private suspend fun connect(onSuccess: () -> Unit) {
        val identity = identity ?: withContext(io) { identify() }.also { identity = it }
        val incoming = Channel<Any>(Channel.UNLIMITED).also { incoming = it }
        val opened = CompletableDeferred<Unit>()
        val wire = openWire(
            SOCKET,
            WireEvents({ opened.complete(Unit) }, { incoming.trySend(it) }, { reason ->
                opened.completeExceptionally(Lost(reason))
                incoming.trySend(Lost(reason))
            }),
        )
        try {
            withTimeoutOrNull(OPEN_MILLIS) { opened.await() } ?: throw Lost("Timeout")
            this.wire = wire
            answers.clear()
            coroutineScope {
                launch { keepAlive(wire) }
                authenticate(wire, identity, onSuccess)
                // Without an answer the settings of the site, read before, say who the user is.
                val patience = launch {
                    delay(PING_MILLIS)
                    welcome(identity, identity.userId, onSuccess)
                }
                for (message in incoming) {
                    if (message is Lost) throw message
                    read(message as String)
                    if (isConnected) patience.cancel()
                }
            }
        } finally {
            // It may have been opened again in the meantime.
            if (this.wire === wire) {
                answers.clear()
                this.wire = null
            }
            wire.close()
        }
    }

    private fun authenticate(wire: Wire, identity: LiveIdentity, onSuccess: () -> Unit) {
        val data = JSONObject().put("jwt", identity.jwt).put("client", "Baduk OGS").put("client_version", BuildConfig.VERSION_NAME)
            .put("device_id", deviceId).put("user_agent", USER_AGENT)
        wire.write("authenticate", data) { answer, error ->
            val id = (answer as? JSONObject)?.optLong("id")
            welcome(identity, if (error != null) 0 else id ?: identity.userId, onSuccess, error)
        }
    }

    private fun welcome(identity: LiveIdentity, userId: Long, onSuccess: () -> Unit, error: String? = null) {
        if (isConnected) return
        val isUser = userId == identity.player.id
        problem = if (isUser) null else {
            this.identity = null
            // Neither the name nor the jwt.
            OgsException(Problem.LIVE_UNAVAILABLE, error ?: "OGS says user $userId, not ${identity.player.id}")
        }
        number++
        onSuccess()
        change(if (isUser) State.READY else State.GUEST)
    }

    private suspend fun keepAlive(wire: Wire) {
        var isHurried = false
        while (true) {
            wire.write("net/ping", JSONObject().put("client", now()).put("drift", drift).put("latency", latency))
            isAnswered = false
            val wasHurried = withTimeoutOrNull(if (isHurried) HURRIED_PING_MILLIS else PING_MILLIS) { hurried.receive() } != null
            if (!wasHurried && !isAnswered) throw Lost("The site no longer answers")
            isHurried = wasHurried
        }
    }

    private fun read(text: String) {
        val message = try {
            JSONArray(text)
        } catch (_: JSONException) {
            return
        }
        when (val name = message.opt(0)) {
            is Number -> answers.remove(name.toInt())?.invoke(message)
            "net/pong" -> readPong(message.optJSONObject(1))
            "user/jwt" -> message.optString(1).takeIf { it.isNotEmpty() }?.let { jwt ->
                identity = identity?.let { LiveIdentity(it.player, it.userId, jwt) }
            }
            is String -> tell { onEvent(name, message.opt(1).orNull()) }
        }
    }

    private fun readPong(data: JSONObject?) {
        isAnswered = true
        val sent = data?.optLong("client") ?: 0
        val server = data?.optLong("server") ?: 0
        val now = now()
        if (sent !in 1..now || server <= 0) return
        latency = now - sent
        drift = now - latency / 2 - server
        tell { onEvent("net/pong", null) }
    }

    private fun change(new: State) {
        if (new == state) return
        states.value = new
        tell { onState(new) }
    }

    private fun tell(event: Listener.() -> Unit) = listeners.toList().forEach { if (it in listeners) it.event() }

    private companion object {
        /** Another one each time the app starts: it says nothing about the phone. */
        val deviceId = UUID.randomUUID().toString()
    }
}

/** Unlike opt, which can answer an object that means null. */
fun Any?.orNull(): Any? = takeUnless { it == JSONObject.NULL }

/** An error of the socket is a text, or an object with one inside. */
fun errorText(error: Any): String = (error as? JSONObject)?.let { json ->
    listOf("message", "error", "errcode", "code").map(json::text).firstOrNull { it.isNotEmpty() }
}.orEmpty().ifEmpty { error.toString() }.take(200)

private val client by lazy {
    OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(0, TimeUnit.SECONDS).followRedirects(false).build()
}

fun openWebSocket(url: String, events: WireEvents): Wire {
    val request = okhttp3.Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
    val socket = client.newWebSocket(
        request,
        object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = events.onOpen()

            override fun onMessage(webSocket: WebSocket, text: String) = events.onText(text)

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                events.onClosed("Closed by the site: $code $reason".trim())
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) =
                events.onClosed(listOfNotNull(response?.let { "HTTP ${it.code}" }, t.message ?: t.javaClass.simpleName).joinToString(" · "))
        },
    )
    return object : Wire {
        override fun send(text: String) = socket.send(text)

        override fun close() {
            // At once, if the other side does not answer.
            if (!socket.close(1000, null)) socket.cancel()
        }
    }
}
