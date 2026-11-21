import app.morphe.extension.music.patches.jam.RemoteSelection;
import org.json.*;

public class SelectionHarness {
    static void check(boolean value) { if (!value) throw new AssertionError(); }
    static JSONObject state() {
        return new JSONObject("{\"session\":{\"online\":true},\"revision\":\"queue:4\",\"items\":[{\"id\":\"10\",\"videoId\":\"same\",\"current\":true},{\"id\":\"11\",\"videoId\":\"next\",\"duration\":200000},{\"id\":\"12\",\"videoId\":\"same\"}],\"clock\":{\"videoId\":\"same\",\"playing\":false,\"position\":3000,\"duration\":180000,\"receivedAt\":20}}");
    }
    static JSONObject play(String id, String item) { return new JSONObject().put("id", id).put("op", "PLAY").put("item", item); }
    public static void main(String[] args) throws Exception {
        RemoteSelection pending = new RemoteSelection();
        JSONObject truth = state();
        check(pending.begin(play("a", "11"), truth, 100));
        JSONObject shown = pending.project(truth, 101);
        check(shown.getJSONArray("items").getJSONObject(1).getBoolean("current"));
        check(!shown.getJSONArray("items").getJSONObject(0).getBoolean("current"));
        JSONObject clock = shown.getJSONObject("clock");
        check(clock.getBoolean("buffering") && !clock.getBoolean("playing") && clock.getLong("position") == 0);
        check(clock.getString("videoId").equals("next") && !clock.has("receivedAt"));
        check(truth.getJSONArray("items").getJSONObject(0).getBoolean("current"));
        check(truth.getJSONObject("clock").getLong("position") == 3000); // never changes actual desktop playback
        check(pending.project(truth, 400).getJSONObject("clock").getString("videoId").equals("next"));
        check(pending.begin(play("b", "12"), truth, 500));
        pending.complete("a"); check(pending.pending());
        check(pending.project(truth, 501).getJSONArray("items").getJSONObject(2).getBoolean("current"));
        check(pending.project(truth, 501).getJSONObject("clock").getLong("duration") > 0); // native clock accepts unknown-duration loading state
        pending.complete("b"); check(!pending.pending()); check(pending.project(truth, 502) == truth);
        check(!pending.begin(play("toggle", "10").put("playing", true), truth, 600));
        check(!pending.begin(new JSONObject().put("id", "ambiguous").put("op", "PLAY").put("videoId", "same"), truth, 600));
        check(!pending.begin(play("missing", "99"), truth, 600));
        pending.begin(play("timeout", "11"), truth, 600); check(pending.project(truth, 10000) == truth); check(!pending.pending());
        pending.begin(play("offline", "11"), truth, 11000); JSONObject offline = state(); offline.getJSONObject("session").put("online", false);
        check(pending.project(offline, 11001) == offline && !pending.pending());
        pending.begin(play("removed", "11"), truth, 12000); JSONObject removed = state(); removed.getJSONArray("items").remove(1);
        check(pending.project(removed, 12001) == removed && !pending.pending());
        System.out.println("PASS: selections stay visible and buffering through old samples; completion/failure/timeout restore truth without resuming pauses");
    }
}
