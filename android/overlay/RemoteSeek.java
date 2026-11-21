package app.morphe.extension.music.patches.jam;

import org.json.*;

/** Main-thread optimistic seek projection. Old samples and old acknowledgements cannot undo a newer gesture. */
public final class RemoteSeek {
    private String id, video;
    private long target, started;
    public void begin(JSONObject command, long now) throws JSONException {
        id = command.getString("id"); video = command.getString("videoId");
        target = command.getLong("position"); started = now;
    }
    public void complete(String request) { if (request.equals(id)) clear(); }
    public void clear() { id = null; video = null; }
    public JSONObject project(JSONObject state, long now) throws JSONException {
        if (id == null) return state;
        JSONObject clock = state.optJSONObject("clock");
        if (clock == null) return state;
        if (!video.equals(clock.optString("videoId")) || now - started > 9000) { clear(); return state; }
        JSONObject copy = new JSONObject(state.toString()), projected = copy.getJSONObject("clock");
        long position = target;
        if (clock.optBoolean("playing")) position += (long) (Math.max(0, now - started) * clock.optDouble("speed", 1));
        projected.put("position", Math.max(0, Math.min(clock.optLong("duration"), position)))
                .put("age", 0).put("generation", clock.optString("generation") + "/seek-" + id);
        projected.remove("receivedAt");
        return copy;
    }
}
