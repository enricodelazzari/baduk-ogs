package baduk.ogs.link;

import baduk.ogs.link.OgsListener;

/**
 * What Baduk OGS, the connection to online-go.com, offers to Baduk. Both apps have a copy of this file,
 * of OgsListener.aidl and of the examples used by the tests, which must stay the same.
 *
 * The service answers the action "baduk.ogs.link.OgsLink" and is protected by the signature permission
 * "io.github.enricodelazzari.baduk.permission.OGS". The commands and the events are in LINK.md.
 */
interface OgsLink {
    /** Goes up when the commands change; 1 for the first. */
    int version();

    /** Runs a command and waits for its answer: a JSON object, with only "error" if it failed. */
    String call(String command, String json);

    /** The events go to this listener, until it is replaced, set to null or its app dies. */
    void listen(OgsListener listener);
}
