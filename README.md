# Baduk OGS

> [!IMPORTANT]
> This app is no longer needed: since version 0.107 [Baduk](https://github.com/enricodelazzari/baduk-client/releases/latest)
> does all this by itself. Remove Baduk OGS, then sign in again from Baduk. There will be no new versions.

The plugin that connects [Baduk](https://github.com/enricodelazzari/baduk-client) to
[online-go.com](https://online-go.com) (OGS): to play there, and to import the finished games of a player.
It has the account and the connection; the games begin and are played in Baduk.

It is unofficial: it is not affiliated with OGS, nor approved by it.

## Using it

Install the APK, next to Baduk 0.102 or later, or 0.105 for the chat. It needs Android 8 or later.

To import finished games, in Baduk open "Games" and tap the folder. The first time, write the OGS username.
Then choose the games and tap "Import". This needs no password. Only finished games are listed: the rules of
OGS forbid computer help in the others, and Baduk can analyze the games it imports.

To play, sign in: from Baduk, or opening Baduk OGS by its icon and tapping "Sign in with OGS". Then everything
is in Baduk: live games against an opponent found by OGS, correspondence games, challenges, undo, resignation,
the count at the end and the chat. Not here: rengo, and publishing a live challenge. During a game the chat has
what the two players write; the lines of who watches appear when it ends.

"Tell me when it is my turn" sends a notification when, in a correspondence game, an opponent has moved or a
game has begun with your move, or when a challenge has arrived. It is off until you turn it on. The app then
looks about every half hour, and the phone can delay it, for example to save the battery. Each turn is told
once, and not if you have already seen it in Baduk. If you play on the website, the app can take up to three
hours to notice that the turn is no longer yours, and tells the next one after that.

"Tell me when my opponent writes", also off, does the same for the chat of the correspondence games, at the same
half hour. On the lock screen there is who wrote, not what. A line in a live game that you have left is not told.

## Signing in to OGS

The app signs in with OAuth 2 (authorization code with PKCE), and OGS must know it. Its owner registers
it once on <https://online-go.com/oauth2/applications/>:

- client type: Public;
- authorization grant type: Authorization code;
- redirect URI: `gobo://baduk-ogs/callback`.

The client id goes in `gradle.properties`, as `ogsClientId`. It is not a secret, and the client secret
is not used. Without the id the app can be built, but not sign in.

## How Baduk uses it

To play, Baduk binds a service, whose commands and events are in [LINK.md](LINK.md). Only an app signed with the
same key can use it. The connection for live games is a WebSocket, open only while something needs it: a game on
the screen, the search of an opponent or the list of the open challenges. The chat is only there, not in the REST API:
to tell the new lines, the half-hour check opens one for some seconds, at most 20. A move counts as played only when OGS
shows it, and is never sent twice: if its answer is lost, the app connects again and looks at the game.

To import, Baduk starts, for a result, the activity with the action `baduk.ogs.PICK_GAMES`, with this extra:

- `gameIds`, a `long[]`: the OGS games it already has, which cannot be chosen.

The answer is `RESULT_CANCELED`, or `RESULT_OK` with:

- in `clipData`, a `content://` URI for each chosen game, which Baduk may read: its SGF file;
- `endedAt`, a `long[]` in the same order: when each game ended, in milliseconds.

The files stay until the next time Baduk asks for games.

## Building

You need JDK 21 and the Android SDK, with platform 37.2, and `ANDROID_HOME` set.

```sh
./gradlew :app:testDebugUnitTest    # tests, no phone and no network needed
./gradlew :app:installDebug         # install on the connected phone
```

The tests also save pictures of the screens in `app/build/screenshots`.

## Releasing

Every push is tested and built by GitHub Actions. To publish a version, write it in
`app/build.gradle.kts`, with a `versionCode` greater than the last one, and push to `main` a commit called
`Release` and the version, such as `Release 0.5`: GitHub Actions creates the tag and the release. A tag pushed
by hand works too.

The repository needs the same secrets as
[Baduk](https://github.com/enricodelazzari/baduk-client#releasing), with the same key. Without them nothing is published.

## Privacy

The app collects nothing. It only connects to online-go.com.

To import, it only sends the username you write and the numbers of the player and of the games to read.
The username stays on the phone, to not ask for it again.

To play, you sign in on the website of OGS, in the browser: the app never sees the password. It receives two
tokens, which let it act for you; it keeps them on the phone, encrypted with a key of the Android Keystore,
and sends them only to online-go.com. From there it gets another one for live games, which it never writes on
the phone. It sends what you do and write in the games, the challenges you send, accept, decline or withdraw, the search
of an opponent, how long the messages take to arrive, and a random number that changes each time the app starts.
"Sign out" deletes the tokens from the phone and asks OGS to revoke them. Baduk receives your name, the games and
their chats, not the tokens.

If you want to be told when it is your turn, about every half hour the app asks OGS for your games in
progress, also while it is closed. To not tell the same turn twice it keeps on the phone, for each game, its
number, how many moves it has, the time left and the name of the opponent, and the numbers of the challenges
received, until you turn this off or sign out. The names are also in the notifications, on the lock screen
too. For the chat it opens for some seconds the live connection, so OGS may show you online, and keeps only when
the last line was written, not the words, which are only in the notification. No other service is involved.

OGS is a free service: the app sends one request at a time and never insists after an error. If the live
connection falls it tries again, waiting longer each time, up to half a minute.

## License

[MIT](LICENSE). The libraries (AndroidX, Kotlin and, for the WebSocket, OkHttp) and the font have their own
licenses, listed in the app.
