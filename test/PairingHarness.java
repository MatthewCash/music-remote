package app.morphe.extension.music.patches.jam;

import java.io.DataInputStream;
import org.json.JSONObject;

public final class PairingHarness {
    public static void main(String[] args) throws Exception {
        DataInputStream input = new DataInputStream(System.in);
        int side = input.readInt();
        byte[] pixels = input.readNBytes(side * side);
        String text = RemotePairing.decode(pixels, side, side);
        RemotePairing pairing = RemotePairing.parse(text);
        if (!"ws://192.168.0.10:9863/v1/ws".equals(pairing.url) || !"a".repeat(64).equals(pairing.token)) throw new AssertionError("QR changed pairing data");
        byte[] rotated = new byte[pixels.length];
        for (int y = 0; y < side; y++) for (int x = 0; x < side; x++) rotated[x * side + side - y - 1] = pixels[y * side + x];
        if (!text.equals(RemotePairing.decode(rotated, side, side))) throw new AssertionError("Rotated QR did not decode");
        for (JSONObject bad : new JSONObject[]{new JSONObject(text).put("version", 2), new JSONObject(text).put("version", "1"),
                new JSONObject(text).put("type", "other"), new JSONObject(text).put("token", "wrong"),
                new JSONObject(text).put("url", "https://pc/"), new JSONObject(text).put("url", "ws://user:secret@pc:9863"),
                new JSONObject(text).put("url", "ws://pc:9863/wrong"), new JSONObject(text).put("extra", true)}) {
            try { RemotePairing.parse(bad.toString()); throw new AssertionError("Accepted invalid pairing"); }
            catch (java.io.IOException expected) { }
        }
        try { RemotePairing.parse(" ".repeat(2049)); throw new AssertionError("Accepted oversized pairing"); }
        catch (java.io.IOException expected) { }
        System.out.println("PASS");
    }
}
