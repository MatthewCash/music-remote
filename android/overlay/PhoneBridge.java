package app.morphe.extension.music.patches.jam;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.*;
import org.java_websocket.WebSocket;
import org.java_websocket.drafts.Draft_6455;
import org.java_websocket.handshake.ServerHandshake;
import org.java_websocket.client.WebSocketClient;

/** Authenticated, bounded JSON WebSocket transport. No HTTP polling, binary/audio, or proxy routes. */
public final class PhoneBridge {
    private static BridgeClient client;
    private static ScheduledExecutorService timers;
    private static WebSocket peer;
    private static String token, device, desktop = "";
    private static JSONObject snapshot;
    private static String playerStatus = "";
    private static long lastSeen, lastPeerMessage;
    private static double sampleAge;
    private static Consumer<JSONObject> observer;
    private static final Map<String, Pending> pending = new LinkedHashMap<>();
    private static final LinkedHashMap<String, JSONObject> completed = new LinkedHashMap<>();
    private static final class Pending {
        final JSONObject command;
        final CompletableFuture<JSONObject> result = new CompletableFuture<>();
        Pending(JSONObject command) { this.command = command; }
    }
    private static long monotonic() { return System.nanoTime() / 1000000; }
    private static boolean online() { return peer != null && peer.isOpen() && snapshot != null && monotonic() - lastPeerMessage < 15000 && sampleAge + monotonic() - lastSeen < 15000; }

    public static synchronized void observe(Consumer<JSONObject> listener) { observer = listener; }
    private static void publish() throws JSONException {
        Consumer<JSONObject> listener = observer;
        if (listener != null) listener.accept(view());
    }
    public static synchronized JSONObject view() throws JSONException {
        JSONObject value = snapshot == null ? new JSONObject() : new JSONObject(snapshot.toString());
        value.put("ok", true).put("session", new JSONObject().put("role", snapshot == null ? "Joining" : "Participant")
                .put("paired", true).put("allowGuestEdits", true).put("online", online())
                .put("bridgeConnected", peer != null && peer.isOpen() && monotonic() - lastPeerMessage < 15000)
                .put("playerStatus", playerStatus));
        JSONObject clock = value.optJSONObject("clock");
        if (clock != null) {
            double age = sampleAge + Math.max(0, monotonic() - lastSeen);
            double position = clock.optDouble("position");
            if (clock.optBoolean("playing")) position += Math.min(15000, age) * clock.optDouble("speed", 1);
            clock.put("position", Math.max(0, Math.min(clock.optDouble("duration"), position))).put("age", 0);
            if (!online() || age > 15000) clock.put("playing", false).put("buffering", false).put("generation", clock.optString("generation") + "/stale");
        }
        return value;
    }

    public static JSONObject command(JSONObject command) throws Exception {
        Pending entry;
        String id = command.getString("id");
        synchronized (PhoneBridge.class) {
            if (!online()) return view().put("ok", false).put("error", "Desktop offline; phone playback remains disabled");
            if (completed.containsKey(id)) return new JSONObject(completed.get(id).toString());
            entry = pending.get(id);
            if (entry == null) {
                if (pending.size() >= 64) throw new IllegalStateException("Too many pending commands");
                entry = new Pending(new JSONObject(command.toString()));
                pending.put(id, entry);
                peer.send(new JSONObject().put("type", "command").put("command", new JSONObject(command.toString()).put("ttlMs", 8000)).toString());
            }
        }
        try { return entry.result.get(8, TimeUnit.SECONDS); }
        catch (TimeoutException error) {
            synchronized (PhoneBridge.class) {
                finish(id, false, "Desktop did not acknowledge; outcome unknown. Refresh before retrying.");
                return entry.result.get();
            }
        }
    }
    private static void finish(String id, boolean ok, String error) throws JSONException {
        Pending entry = pending.get(id);
        if (entry == null) return;
        JSONObject result = view().put("ok", ok).put("replyTo", id);
        if (!ok) result.put("error", error);
        pending.remove(id);
        completed.put(id, result);
        if (completed.size() > 512) completed.remove(completed.keySet().iterator().next());
        entry.result.complete(result);
    }

    private static void acceptState(JSONObject body) throws Exception {
        JSONObject next = body.getJSONObject("snapshot");
        JSONArray rows = next.getJSONArray("items");
        if (rows.length() > 2000) throw new IOException("Queue too large");
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            if (!row.getString("id").matches("\\d{1,15}") || !ids.add(row.getString("id")) || !row.getString("videoId").matches("[\\w-]{11}")) throw new IOException("Invalid queue identity");
        }
        JSONObject clock = next.getJSONObject("clock");
        double position = clock.getDouble("position"), duration = clock.getDouble("duration"), speed = clock.getDouble("speed");
        if (!Double.isFinite(position) || !Double.isFinite(duration) || !Double.isFinite(speed) || position < 0 || duration < 0 || speed < 0 || speed > 16) throw new IOException("Invalid clock");
        next.getString("revision");
        if (snapshot != null && snapshot.getJSONObject("clock").optString("generation").equals(clock.optString("generation"))
                && snapshot.getJSONObject("clock").optLong("sequence") >= clock.optLong("sequence")) return;
        snapshot = new JSONObject(next.toString());
        playerStatus = "";
        double age = body.optDouble("sampleAgeMs", 0), latency = body.optDouble("oneWayMs", 0);
        sampleAge = (Double.isFinite(age) ? Math.min(60000, Math.max(0, age)) : 0)
                + (Double.isFinite(latency) ? Math.min(1000, Math.max(0, latency)) : 0);
        lastSeen = monotonic();
        publish();
    }

    private static void disconnected(WebSocket connection) throws JSONException {
        if (peer != connection) return;
        peer = null;
        playerStatus = "";
        for (String id : new ArrayList<>(pending.keySet())) finish(id, false, "Desktop disconnected; command outcome unknown");
        publish();
    }

    public static URI address(String address) throws IOException {
        try {
            URI uri = new URI(address.trim());
            if (!("ws".equals(uri.getScheme()) || "wss".equals(uri.getScheme())) || uri.getHost() == null
                    || uri.getPort() == 0 || uri.getPort() > 65535
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || !(uri.getPath().isEmpty() || "/".equals(uri.getPath()) || "/v1/ws".equals(uri.getPath())))
                throw new IOException("Use ws://PC-address:9863 or wss://PC-address");
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort() == -1 ? ("wss".equals(uri.getScheme()) ? 443 : 9863) : uri.getPort(), "/v1/ws", null, null);
        } catch (java.net.URISyntaxException error) { throw new IOException("Invalid PC address"); }
    }
    public static synchronized void start(String address, String secret, String identity) throws IOException {
        if (client != null) return;
        if (!secret.matches("[a-f0-9]{64}") || !identity.matches("[\\w-]{1,80}")) throw new IOException("Configure the PC address and pairing token first");
        token = secret; device = identity;
        URI uri = address(address);
        timers = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "music-remote-reconnect"); thread.setDaemon(true); return thread;
        });
        connect(uri);
        timers.scheduleAtFixedRate(() -> { synchronized (PhoneBridge.class) {
            try {
                if (peer != null && peer.isOpen()) peer.send(new JSONObject().put("type", "ping").put("id", "health").toString());
                if (!online()) publish();
            } catch (Exception ignored) { }
        } }, 2, 2, TimeUnit.SECONDS);
    }
    private static void connect(URI uri) {
        client = new BridgeClient(uri);
        client.connect();
    }
    public static synchronized void stop() {
        BridgeClient previous = client;
        client = null;
        if (timers != null) timers.shutdownNow();
        timers = null;
        peer = null;
        if (previous != null) previous.close(1000, "Remote mode ended");
        for (String id : new ArrayList<>(pending.keySet())) try { finish(id, false, "Remote mode ended"); } catch (JSONException ignored) { }
        snapshot = null; desktop = ""; completed.clear();
    }
    private static final class BridgeClient extends WebSocketClient {
        BridgeClient(URI uri) {
            super(uri, new Draft_6455(Collections.emptyList(), 1024 * 1024), null, 5000);
            setConnectionLostTimeout(10);
            setDaemon(true);
        }
        @Override public void onError(Exception error) { /* onClose schedules reconnect; never log pairing data. */ }
        @Override public void onOpen(ServerHandshake handshake) {
            synchronized (PhoneBridge.class) {
                if (client != this) { close(); return; }
                 try { send(new JSONObject().put("type", "hello").put("device", device).put("token", token).put("playerStatus", true).toString()); }
                catch (Exception error) { close(); }
                timers.schedule(() -> { synchronized (PhoneBridge.class) {
                    if (client == this && peer != this) close(1008, "PC handshake timed out");
                } }, 4, TimeUnit.SECONDS);
            }
        }
        @Override public void onClose(int code, String reason, boolean remote) {
            synchronized (PhoneBridge.class) {
                if (client != this) return;
                try { disconnected(this); } catch (JSONException ignored) { }
                timers.schedule(() -> { synchronized (PhoneBridge.class) {
                    if (client == this) PhoneBridge.connect(getURI());
                } }, code == 1008 ? 10 : 2, TimeUnit.SECONDS);
            }
        }
        @Override public void onMessage(ByteBuffer bytes) { close(1003, "Binary messages are not supported"); }
        @Override public void onMessage(String text) {
            synchronized (PhoneBridge.class) {
                if (client != this || !isOpen()) return;
                try {
                    JSONObject message = new JSONObject(text);
                    String type = message.optString("type");
                    if (peer != this) {
                        String identity = message.getString("desktop");
                        if (!"ready".equals(type) || message.optInt("protocol") != 2 || !identity.matches("[\\w-]{1,80}")) throw new IOException("Invalid PC handshake");
                         if (!desktop.equals(identity)) completed.clear();
                         snapshot = null;
                         peer = this; desktop = identity; lastPeerMessage = monotonic();
                         publish();
                        return;
                    }
                    lastPeerMessage = monotonic();
                    if ("state".equals(type) || "ack".equals(type)) {
                        if (message.has("snapshot")) acceptState(message);
                        if ("ack".equals(type)) {
                            JSONObject result = message.getJSONObject("result");
                            Pending request = pending.get(result.getString("id"));
                            if (request != null && "VOLUME".equals(request.command.optString("op"))
                                    && result.optBoolean("ok") && result.optJSONObject("volume") != null && snapshot != null)
                                snapshot.put("volume", result.getJSONObject("volume"));
                            finish(result.getString("id"), result.optBoolean("ok"), result.optString("error", "Desktop rejected command"));
                        }
                     } else if ("playerStatus".equals(type)) {
                         snapshot = null;
                         playerStatus = message.optString("reason");
                         publish();
                     } else if (!"pong".equals(type)) throw new IOException("Unsupported PC message");
                } catch (Exception error) { close(1008, "Invalid PC message"); }
            }
        }
    }
}
