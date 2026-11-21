package app.morphe.extension.music.patches.jam;

import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Retain known display titles through incomplete desktop samples; never expose content IDs. */
public final class RemoteTitles {
    private final Map<String, String> known = new LinkedHashMap<>();

    public void clear() { known.clear(); }

    public JSONObject project(JSONObject state) throws JSONException {
        JSONArray rows = state.optJSONArray("items");
        if (rows == null) return state;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String video = row.optString("videoId"), title = row.optString("title").trim();
            if (video.isEmpty() || title.isEmpty() || title.equals(video) || title.equals("Loading…")) continue;
            known.remove(video);
            known.put(video, row.getString("title"));
            if (known.size() > 256) known.remove(known.keySet().iterator().next());
        }
        JSONObject copy = null;
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String video = row.optString("videoId"), title = row.optString("title").trim();
            if (!title.isEmpty() && !title.equals(video) && !title.equals("Loading…")) continue;
            String replacement = known.get(video);
            if (replacement == null) replacement = "Loading…";
            if (replacement.equals(row.optString("title"))) continue;
            if (copy == null) copy = new JSONObject(state.toString());
            copy.getJSONArray("items").getJSONObject(i).put("title", replacement);
        }
        return copy == null ? state : copy;
    }
}
