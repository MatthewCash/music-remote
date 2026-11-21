package app.morphe.extension.music.patches.jam;

import java.io.*;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** JVM harness: exercises the actual embedded Android transport, not a JS reimplementation. */
public final class BridgeHarness {
    public static void main(String[] args) throws Exception {
        PhoneBridge.start(args[0], args[1], args[2]);
        System.out.println("READY");
        BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        for (String line; (line = input.readLine()) != null;) {
            JSONObject request = new JSONObject(line);
            if (request.optBoolean("stop")) { PhoneBridge.stop(); break; }
            if (request.optBoolean("view")) { System.out.println(PhoneBridge.view()); continue; }
            new Thread(() -> {
                try { System.out.println(PhoneBridge.command(request)); System.out.flush(); }
                catch (Exception error) { System.out.println("ERROR " + error); }
            }).start();
        }
    }
}
