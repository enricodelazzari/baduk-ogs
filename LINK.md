# The link between Baduk and Baduk OGS, version 1

`call(command, json)` answers a JSON object. A failure is `{"error": {"problem": "...", "details": "...", "code": 0}}`: problem is a name of the enum Problem of the plugin (SIGNED_OUT, NO_CONNECTION, TOO_MANY_REQUESTS, NO_ANSWER, BAD_ANSWER, CHALLENGE_TAKEN, CHALLENGE_REFUSED, NO_PLAYER, YOURSELF, MOVE_REFUSED, MOVE_NOT_RECEIVED: it can be sent again, CHALLENGE_NOT_RECEIVED: the same, CHAT_REFUSED: OGS did not take the line of the chat, or it is empty, too long, or the user does not play there, LIVE_UNAVAILABLE: OGS does not recognize the user for live games, NOT_FINISHED: the game still goes on...; an unknown one is a general failure), details is text for the curious, code the HTTP one or 0.
Unknown fields and events are ignored, missing ones have the default. Colors are "black"/"white". Points are [x, y] from 0, from the top left; a pass is [-1, -1]. Times: durations in ms; moments in the ms of SystemClock.elapsedRealtime(), the same for all the apps of a phone.

| Command | Argument | Answer |
|---|---|---|
| account | {} | {signedIn, canSignIn, user: {id, name, rank}} rank: 0 = 30 kyu, 30 = 1 dan, null unknown |
| signOut | {} | {} |
| overview | {} | {games: [GameSummary], received: [Challenge], waiting: [Challenge]} |
| openChallenges | {} | {challenges: [Challenge], notUnderstood: n, details} |
| newChallenge | {opponent: name or null, size, days, ranked, color: "automatic"/"black"/"white", rules: "japanese"/"chinese"} | {} |
| accept | {key} | {gameId} 0 if not known |
| remove | {key} | {} withdraws one's own, declines that of another |
| findMatch | {size, speed: "blitz"/"rapid"/"live"} | {} then the event match |
| cancelMatch | {} | {} |
| watchGame | {id} | {} then the events game and chat, at once and for every change, until unwatchGame |
| unwatchGame | {id} | {} |
| act | {id, kind, point, moveNumber, stones, removed, text} | {} when the site accepted it. kind: move (point, moveNumber: how many moves there were), pass (moveNumber), resign, cancel, requestUndo, acceptUndo, cancelUndo, setRemoved (stones, removed: true/false), acceptRemoved (stones), rejectRemoved, chat (text, moveNumber: may be missing) |
| sgf | {id} | {sgf, endedAt (ms since 1970)} of a finished game |
| notifications | {}, or {on}, {chat} or both | {on, permitted, chat} on: the turns and the challenges; chat: what the opponents write. Each is by itself, off by default; chat missing (plugin 0.4): do not show its switch |

To sign in Baduk starts the activity with the action "baduk.ogs.SIGN_IN" (category DEFAULT, package of the plugin): it opens the browser and, at the end, comes back to Baduk.
A notification of the plugin opens Baduk: launch intent plus the extra "ogsGameId" (long; 0 = only the page of OGS), and "ogsChat" (true) if it is about the chat of that game, with the flags NEW_TASK, CLEAR_TOP and SINGLE_TOP: with NEW_TASK alone, if Baduk is already open, Android only brings it to the front and the extra is lost. The PendingIntent of each notification needs its own request code, or FLAG_UPDATE_CURRENT, because extras do not tell two of them apart.

| Event | Content |
|---|---|
| game | Game |
| chat | {gameId, isWhole, lines: [ChatLine], removed: [ids]} isWhole true: the lines replace all those known; false: they are added, or replace the one with the same id. removed: the site took them away |
| match | {state: "searching"/"found"/"cancelled"/"failed", gameId, error} |
| overviewChanged | {} something changed: ask again when on the screen |
| challengesChanged | {} the same for openChallenges, at most every 3 s |
| connection | {state: "connected"/"connecting"/"refused", error} only while a live game, a search or the open challenges need it; refused: LIVE_UNAVAILABLE, live games cannot be played, but the rest works. error is null, or as in a failure |
| signedOut | {} |

GameSummary: {id, name, width, height, opponent: Player, userColor, isUserTurn, isLive, moveNumber, phase, timeLeft (ms of who has to move, or null), moves, colors, setup, firstColor (as in Game, for the small board; may be missing)}
Challenge: {key, isDirect, isOwn, challenger: Player, challenged: Player or null, isLive, width, height, ranked, rules, handicap (null automatic), komi (null automatic), color (of the user if they accept, or theirs if isOwn; null automatic), private, analysisDisabled, canAccept, time: Time}
Time: {system: "fischer"/"byoyomi"/"canadian"/"simple"/"absolute"/"none", main, step, max, count, pausedOnWeekends} main: at the start; step: for each move, period or group of stones; count: periods or stones
Player: {id, name, rank}
Game: {id, name, width, height, black: Player, white: Player, userColor (null: watching), rules, ranked, handicap, komi, isLive, time: Time, setup: {black: [points], white: [points]}, firstColor, moves: [points], colors: who played each move, a letter for each, as "bwbw", phase: "play"/"stone removal"/"finished", turn: color or null, clock: Clock or null, undoRequestedAt: move number or null, undoRequestedBy: color or null, removed: [points], removedAcceptedBy: [colors], removalEndsBy: moment or null, score: {black, white, blackPoints: [points], whitePoints: [points]} or null, canCancel, canUndo, canChat: the user can write now (they play, and the socket knows them; also after the end); missing (plugin 0.4): there is no chat,
  result: {winner: color or null, outcome: the text of the site} or null, isStale: true while the connection is being made again}
ChatLine: {id, player: Player, isOwn, isOpponent, text, at (ms since 1970, by the clock of the site), moveNumber or null, kind: "main"/"malkovich"/"other"} both false: somebody who watches. malkovich: private thoughts, only those of the user until the game ends. other: not words (a variation, a review), the text is empty
Clock: {running: color or null (paused, or not begun), since: moment from which it runs, paused: bool, black: Side, white: Side, startsBy: moment or null (first moves of a live game)}
Side: {main, periods, period, stones} main: ms left at "since"; periods: byo-yomi periods left, the running one included; period: ms left of the period (byoyomi) or of the group of stones (canadian); stones: left to play (canadian). With "simple" main is what is left for the move and the rest is 0; with "none" everything is 0.
What a side shows at a moment is computed by Baduk from this. Baduk computes the stones on the board, the captures and the illegal moves with its own engine; the site has the last word.

- colors: the moves do not always alternate, with free handicap stones or when a game goes on after the count. If it is missing they alternate from firstColor.
- score: how the site counts the removed stones, only when it has said it: null after somebody has changed them, until it counts again. removalEndsBy: then the site ends the count by itself.
- error of match, too, is null or as in a failure.
- act waits until the site has shown that it happened, also through a new connection. It never sends anything twice: a move that is already there at moveNumber is accepted, and if there is another one the answer is MOVE_REFUSED. With NO_ANSWER it is not known: look at the next event game.
- Without the socket a correspondence game goes on with move and pass only; canCancel and canUndo are then false, and the other kinds answer NO_CONNECTION or LIVE_UNAVAILABLE. isStale is always false for these games.
- openChallenges has only those that the user can accept, not their own. notUnderstood > 0 with an empty list: say this, with the details, instead of "no challenges". The first call can wait for some seconds.
- overview may answer with what it read up to 20 seconds before, unless something was done or has changed.
- notifications with {on: true} stays off if permitted is false: only the plugin can ask for the permission, so open it by its icon.
- What overview answers counts as seen: it is not notified. Neither is a watched game.
- act is for a watched game. cancelMatch answers when it is clear how the search ended, within some seconds: the event match, also "found", comes before.
- listen(null), or the death of the listener, forgets the watched games, the search and the open challenges.
- chat, whole: after watchGame (also of a game already watched), after every new connection, when the phase of the game changes, because at the end there is more to read, and when the site empties it. It can come twice in a row, the first time still empty. At most the last 500 lines. Without the socket, as in a correspondence game that OGS only tells through REST, there is no event chat.
- text and names of the chat come from other people: they are plain, on one line, without control and direction characters, at most 1000 characters, but still to be shown as text only.
- act chat: the text is trimmed, on one line, at most 300 characters, always in the main chat. {} when the site has shown it; with NO_ANSWER it is not known: do not send it again by yourself, look at the next event chat. It does not make a move wait.
- During the game what who watches writes does not arrive, nor the private thoughts of the opponent, although the site sends them: they may say how the game goes. They arrive when it ends.
- notifications of the chat: only of correspondence games in progress that are not watched, every half hour, one for each game; only lines of the opponent, kind main, after the switch was turned on, and that neither the event chat of a watched game has told nor the user has answered. If the turn is new too, this one says both. {chat: true} stays false if the notifications, or only this kind, are blocked in the phone.
