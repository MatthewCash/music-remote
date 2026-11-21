package app.morphe.extension.music.patches.jam;

import java.io.IOException;
import org.json.JSONObject;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.util.Collections;

/** Versioned, bounded QR payload. Parsing never writes settings or starts a connection. */
public final class RemotePairing {
    public final String url, token;
    private RemotePairing(String url, String token) { this.url = url; this.token = token; }

    public static RemotePairing parse(String text) throws Exception {
        if (text == null || text.length() > 2048) throw new IOException("Not a Music Remote pairing QR");
        JSONObject value = new JSONObject(text);
        if (value.length() != 4 || !"music-remote-pair".equals(value.get("type"))
                || !(value.get("version") instanceof Number) || value.getDouble("version") != 1
                || !(value.get("url") instanceof String) || !(value.get("token") instanceof String))
            throw new IOException("Unsupported Music Remote pairing QR");
        String token = value.getString("token"), url = value.getString("url");
        if (!token.matches("[a-f0-9]{64}") || url.length() > 512) throw new IOException("Invalid pairing QR");
        return new RemotePairing(PhoneBridge.address(url).toString(), token);
    }
    public static String decode(byte[] data, int width, int height) throws Exception {
        if (width <= 0 || height <= 0 || (long) width * height > 4000000 || data.length < width * height)
            throw new IOException("Invalid camera frame");
        PlanarYUVLuminanceSource image = new PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false);
        return new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(image)),
                Collections.singletonMap(DecodeHintType.TRY_HARDER, Boolean.TRUE)).getText();
    }
}
