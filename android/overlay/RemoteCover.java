package app.morphe.extension.music.patches.jam;

import android.graphics.Bitmap;
import app.morphe.extension.shared.requests.Requester;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;

public final class RemoteCover {
    static Bitmap prepare(Bitmap bitmap, String source) {
        if (bitmap == null || bitmap.getWidth() == bitmap.getHeight() || !source.startsWith("https://i.ytimg.com/")) return bitmap;
        int width = bitmap.getWidth(), height = bitmap.getHeight();
        int[] pixels = new int[width * height];
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height);
        int[] crop = CoverCrop.bounds(width, height, pixels);
        return Bitmap.createBitmap(bitmap, crop[0], crop[1], crop[2], crop[3]);
    }

    static byte[] load(String source) throws IOException {
        // Album audio thumbnails on ytimg commonly wrap the square cover in a video canvas.
        // Prefer the high-resolution source, but don't lose artwork when that rendition is absent.
        String large = source.startsWith("https://i.ytimg.com/vi/")
                ? source.replaceFirst("/(hq|mq|sd)default\\.jpg", "/maxresdefault.jpg") : source;
        if (!large.equals(source)) try { return download(large); } catch (IOException ignored) { }
        return download(source);
    }

    private static byte[] download(String url) throws IOException {
        HttpURLConnection connection = Requester.openConnection(url);
        connection.setConnectTimeout(5000); connection.setReadTimeout(5000);
        connection.setInstanceFollowRedirects(false);
        try (InputStream input = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192]; int count;
            while ((count = input.read(buffer)) != -1) {
                if (out.size() + count > 2097152) throw new IOException("Artwork too large");
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        } finally { connection.disconnect(); }
    }
    private RemoteCover() {}
}
