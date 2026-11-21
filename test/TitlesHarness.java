import app.morphe.extension.music.patches.jam.RemoteTitles;
import org.json.*;

public class TitlesHarness {
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    static JSONObject state(String video, String title) {
        return new JSONObject().put("items", new JSONArray().put(new JSONObject().put("videoId", video).put("title", title)));
    }
    static String title(JSONObject state) { return state.getJSONArray("items").getJSONObject(0).getString("title"); }
    public static void main(String[] args) throws Exception {
        RemoteTitles titles = new RemoteTitles();
        JSONObject known = state("abcdefghijk", "Known clicked title");
        check(titles.project(known) == known); // no copying or rewriting complete samples
        JSONObject pending = state("abcdefghijk", "abcdefghijk");
        check(title(titles.project(pending)).equals("Known clicked title"));
        check(title(pending).equals("abcdefghijk")); // transport truth is unchanged
        check(title(titles.project(state("abcdefghijk", ""))).equals("Known clicked title"));
        check(title(titles.project(state("abcdefghijk", "Loading…"))).equals("Known clicked title"));
        check(title(titles.project(state("other_video", "other_video"))).equals("Loading…"));
        titles.project(state("abcdefghijk", "Resolved title"));
        check(title(titles.project(pending)).equals("Resolved title"));
        titles.clear();check(title(titles.project(pending)).equals("Loading…"));
        System.out.println("PASS: known titles survive incomplete desktop snapshots, and IDs are never display fallbacks");
    }
}
