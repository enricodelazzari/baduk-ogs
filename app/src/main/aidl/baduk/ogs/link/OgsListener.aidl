package baduk.ogs.link;

/** Gets the events, one at a time and in order. */
oneway interface OgsListener {
    void onEvent(String event, String json);
}
