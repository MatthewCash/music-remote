package app.morphe.extension.music.patches.jam;
import org.json.*;

public final class SeekHarness {
    private static JSONObject state(String video, long position) throws Exception {
        return new JSONObject().put("clock", new JSONObject().put("videoId", video).put("position", position)
                .put("duration", 180000).put("playing", true).put("speed", 1).put("generation", "desktop").put("sequence", 10));
    }
    private static JSONObject command(String id, long position) throws Exception {
        return new JSONObject().put("id", id).put("videoId", "abcdefghijk").put("position", position);
    }
    private static void check(boolean value) { if (!value) throw new AssertionError("Seek projection regression"); }
    public static void main(String[] args) throws Exception {
        RemoteSeek seek = new RemoteSeek();
        seek.begin(command("first", 90000), 1000);
        JSONObject old = state("abcdefghijk", 10000);
        check(seek.project(old, 1000).getJSONObject("clock").getLong("position") == 90000);
        check(seek.project(old, 1300).getJSONObject("clock").getLong("position") == 90300);
        seek.begin(command("second", 30000), 1400);
        seek.complete("first");
        check(seek.project(old, 1500).getJSONObject("clock").getLong("position") == 30100);
        seek.complete("second");
        check(seek.project(state("abcdefghijk", 31000), 1600).getJSONObject("clock").getLong("position") == 31000);
        seek.begin(command("third", 90000), 2000);
        check(seek.project(state("new-track-id", 1000), 2100).getJSONObject("clock").getLong("position") == 1000);
        System.out.println("PASS: optimistic seeks remain stable through delayed snapshots and acknowledgements");
    }
}
