# Baduk OGS

> [!WARNING]
> This app is still in development and is not ready for use.

The plugin that lets [Baduk](https://github.com/enricodelazzari/baduk-client) import the finished
public games of a player of [online-go.com](https://online-go.com) (OGS). It needs no password.

It is unofficial: it is not affiliated with OGS, nor approved by it.

## Using it

1. Install the APK. It needs Android 8 or later.
2. In Baduk, open "Games" and tap the folder.
3. The first time, write the OGS username. Then choose the games and tap "Import".

Only finished games are listed: the rules of OGS forbid computer help in the others, and Baduk can
analyze the games it imports.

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

The app collects nothing. It only connects to online-go.com, and only sends it the username you
write and the numbers of the player and of the games to read. The username stays on the phone, to
not ask for it again.

OGS is a free service: the app sends one request at a time and never insists after an error.

## License

[MIT](LICENSE). The libraries and the font have their own licenses, listed in the app.
