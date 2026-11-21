package app.morphe.extension.music.patches.jam;

import android.view.View;
import app.morphe.extension.shared.Utils;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

public final class LyricsHarness {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private static final class Source implements RemoteLyrics.Requests {
        final LinkedBlockingQueue<CompletableFuture<Object>> pending = new LinkedBlockingQueue<>();
        public CompletableFuture<Object> patch_remoteNext(Object item) {
            CompletableFuture<Object> future = new CompletableFuture<>();
            pending.add(future);
            return future;
        }
        public String patch_remoteResponseId(Object response) { return response.toString(); }
        CompletableFuture<Object> next() throws Exception {
            CompletableFuture<Object> result = pending.poll(2, TimeUnit.SECONDS);
            check(result != null, "Native lookup must start");
            return result;
        }
    }
    private static final class Target implements RemoteLyrics.Panels {
        final View view = new View();
        final List<Object> rendered = new ArrayList<>();
        String panelId = "";
        final List<String> opened = new ArrayList<>();
        public View patch_remotePanelView() { return view; }
        public String patch_remotePanelId() { return panelId; }
        public void patch_remoteOpenPanel(String id) { panelId = id; opened.add(id); }
        public void patch_remotePanels(Object response) {
            check(RemoteLyrics.forceRefresh(), "Existing native panel IDs must be forcibly refreshed");
            rendered.add(response);
            if (!RemoteLyrics.preservePanel()) panelId = "";
        }
    }
    private static void drain() throws Exception {
        Runnable task = Utils.main.poll(2, TimeUnit.SECONDS);
        check(task != null, "Native result must return to the UI thread");
        task.run();
    }
    public static void main(String[] args) {
        try {
            Source source = new Source(); Target target = new Target();
            List<Object> actions = new ArrayList<>();
            RemoteLyrics.Actions buttons = actions::add;
            RemoteLyrics.captureActions(buttons);
            RemoteLyrics.captureRequests(source);
            RemoteLyrics.capturePanels(target);
            check(!RemoteLyrics.panels(target, "local"), "Local mode must retain native updates");
            DesktopRemote.remote = true;
            Target unrelated = new Target(); unrelated.view.id = 2;
            RemoteLyrics.capturePanels(unrelated);
            check(!RemoteLyrics.panels(unrelated, "app-local"), "App-wide panels must not replace the watch lyrics target");
            RemoteLyrics.update("a", null);
            check(target.view.alpha == 0, "Previous song lyrics must not stay visible while loading");
            check(source.pending.isEmpty(), "Do not fetch until matching native metadata is available");
            target.panelId = "engagement-panel-music-lyrics";
            RemoteLyrics.update("first-open", null);
            RemoteLyrics.update("a", "a");
            CompletableFuture<Object> a = source.next();
            RemoteLyrics.update("b", "b");
            a.complete("obsolete-a"); drain();
            check(target.rendered.isEmpty(), "An older song response must not overwrite the current identity");
            source.next().complete("b"); drain();
            check(target.rendered.equals(List.of("b")), "Current song must update native panels");
            check(actions.equals(List.of("b")), "Lyrics action must receive the same current watch-next response");
            check(target.panelId.equals("engagement-panel-music-lyrics"), "Lyrics stays open after native track resets and replacement responses");
            check(target.view.alpha == 1 && !RemoteLyrics.forceRefresh(), "Panel must reveal only after the update");
            RemoteLyrics.update("a", "a"); source.next().complete("a"); drain();
            RemoteLyrics.update("b", "b");
            check(target.rendered.equals(List.of("b", "a", "b")), "Returning to a cached song must refresh it again");
            check(source.pending.isEmpty(), "Matching cached presentation data should not refetch");
            // Real-device Lyrics is created on demand and is absent from the
            // replacement response. A show-by-id cannot recreate it after reset.
            target.panelId = "PAmusic_watch_lyrics_panel";
            RemoteLyricsSession.owns = true;
            int before = target.opened.size();
            RemoteLyrics.update("a", "a");
            check(target.panelId.equals("PAmusic_watch_lyrics_panel") && target.opened.size() == before,
                    "Custom on-demand lyrics shell must survive without reset or a reopen command");
            RemoteLyricsSession.owns = false;
            RemoteLyrics.update("bad", "bad"); source.next().complete("wrong-song"); drain();
            check(target.rendered.equals(List.of("b", "a", "b", "a")), "Mismatched native watch-next identities must be rejected");
            int opened = target.opened.size();
            RemoteLyrics.closeRequested(); target.panelId = "";
            RemoteLyrics.update("bad", "bad"); source.next().complete("bad"); drain();
            check(target.opened.size() == opened, "A user close must cancel pending panel restoration");
            check(target.rendered.get(target.rendered.size() - 1).equals("bad"), "Failed requests must be retryable");
            RemoteLyrics.update("c", "c"); CompletableFuture<Object> c = source.next();
            DesktopRemote.remote = false; RemoteLyrics.restore();
            c.complete("stale-after-local"); drain();
            check(target.rendered.equals(List.of("b", "a", "b", "a", "bad", "local")), "Leaving Remote must restore local data and fence in-flight results");
            check(target.view.alpha == 1, "Local lyrics must be visible again");
            System.out.println("PASS: remote lyrics generation fencing, cache identity, forced registration, local restoration");
            System.exit(0);
        } catch (Throwable error) { error.printStackTrace(); System.exit(1); }
    }
}
