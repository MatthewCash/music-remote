package app.morphe.extension.music.patches.jam;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Presentation-only song selection. PhoneBridge keeps the authoritative desktop state. */
public final class RemoteSelection {
    private String request, item;
    private long started;

    public boolean begin(JSONObject command, JSONObject state, long now) throws JSONException {
        if (!"PLAY".equals(command.optString("op")) || command.has("playing") || command.has("playlistId")) return false;
        JSONArray rows = state.optJSONArray("items");
        if (rows == null) return false;
        String selected = command.optString("item"), video = command.optString("videoId");
        JSONObject match = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (!selected.isEmpty() ? selected.equals(row.optString("id")) : video.equals(row.optString("videoId"))) {
                // Video-only requests with duplicate queue entries are ambiguous.
                if (match != null) return false;
                match = row;
            }
        }
        if (match == null) return false;
        request = command.getString("id"); item = match.getString("id"); started = now;
        return true;
    }

    public boolean pending() { return request != null; }
    public void clear() { request = item = null; }
    public void complete(String id) { if (id.equals(request)) clear(); }

    public JSONObject project(JSONObject state, long now) throws JSONException {
        if (!pending()) return state;
        JSONObject session = state.optJSONObject("session");
        if (now - started > 9000 || session == null || !session.optBoolean("online")) { clear(); return state; }
        JSONObject copy = new JSONObject(state.toString());
        JSONArray rows = copy.optJSONArray("items");
        JSONObject selected = null;
        if (rows != null) for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            boolean current = item.equals(row.optString("id"));
            row.put("current", current);
            if (current) selected = row;
        }
        if (selected == null) { clear(); return state; }
        JSONObject clock = copy.optJSONObject("clock");
        if (clock != null) {
            clock.put("videoId", selected.optString("videoId")).put("position", 0)
                    .put("duration", Math.max(1, selected.optLong("duration", 0))).put("playing", false)
                    .put("buffering", true).put("age", 0).put("generation", "selection-" + request);
            clock.remove("receivedAt");
        }
        return copy;
    }
}
