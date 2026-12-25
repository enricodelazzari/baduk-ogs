# Baduk OGS

> [!WARNING]
> This app is still in development and is not ready for use.

The plugin that lets [Baduk](https://github.com/enricodelazzari/baduk-client) import the finished
public games of a player of [online-go.com](https://online-go.com) (OGS). By itself, it plays the
correspondence games of who signs in to OGS.

It is unofficial: it is not affiliated with OGS, nor approved by it.

## Using it

1. Install the APK. It needs Android 8 or later.
2. In Baduk, open "Games" and tap the folder.
3. The first time, write the OGS username. Then choose the games and tap "Import".

Only finished games are listed: the rules of OGS forbid computer help in the others, and Baduk can
analyze the games it imports. This needs no password.

To play, open Baduk OGS by its icon and tap "Sign in with OGS". A game begins with a challenge:

- "New game" publishes one that anyone can accept, or sends it to a player. It waits in the list, where
  it can be withdrawn, until somebody accepts it.
- "Open challenges" are those of the other players: accepting one begins the game at once. Those that
  you cannot accept, because of your rank, are left out.
- The challenges received are in the list too, to accept or decline.

The correspondence games in progress are listed, first those where it is your turn. In a game, touch a point
and then "Play here": a move cannot be taken back.

"Tell me when it is my turn", under the list, sends a notification when an opponent has moved, a game has
begun with your move, or a challenge has arrived. It is off until you turn it on. The app then looks
about every half hour, and the phone can delay it, for example to save the battery: it is not for live
games. Each turn is told once. If you play on the website, the app can take up to three hours to notice that
the turn is no longer yours, and tells the next one after that.

Not here: live games and rengo, whose challenges are not shown either; resigning, chat, undo and the count
at the end, for which a button opens the game on online-go.com. There is no analysis, and games in progress
are never given to Baduk.

## Signing in to OGS

The app signs in with OAuth 2 (authorization code with PKCE), and OGS must know it. Its owner registers
it once on <https://online-go.com/oauth2/applications/>:

- client type: Public;
- authorization grant type: Authorization code;
- redirect URI: `gobo://baduk-ogs/callback`.

The client id goes in `gradle.properties`, as `ogsClientId`. It is not a secret, and the client secret
is not used. Without the id the app can be built, but not sign in.

## How Baduk uses it

Baduk starts, for a result, the activity with the action `baduk.ogs.PICK_GAMES`, with this extra:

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

Every push is tested and built by GitHub Actions. A tag such as `v0.5.0`, pushed or created from the
GitHub website under Releases > Draft a new release, is also published as a GitHub release.

The repository needs the same secrets as
[Baduk](https://github.com/enricodelazzari/baduk-client#releasing), with the same key. Without them
the APK is marked `-test`, and later versions cannot update it.

## Privacy

The app collects nothing. It only connects to online-go.com.

To import, it only sends the username you write and the numbers of the player and of the games to read.
The username stays on the phone, to not ask for it again.

To play, you sign in on the website of OGS, in the browser: the app never sees the password. It receives two
tokens, which let it act for you; it keeps them on the phone, encrypted with a key of the Android Keystore,
and sends them only to online-go.com, together with the moves you play and the challenges you send, accept,
decline or withdraw. "Sign out" deletes the tokens from the phone and asks OGS to revoke them. The choices of
the last new game stay on the phone, but not the name of the opponent.

If you want to be told when it is your turn, about every half hour the app asks OGS for your games in
progress, also while it is closed. To not tell the same turn twice it keeps on the phone, for each game, its
number, how many moves it has, the time left and the name of the opponent, and the numbers of the challenges
received, until you turn this off or sign out. The names are also in the notifications, on the lock screen
too. No other service is involved.

OGS is a free service: the app sends one request at a time and never insists after an error.

## License

[MIT](LICENSE). The libraries and the font have their own licenses, listed in the app.
