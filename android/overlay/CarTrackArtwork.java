package app.morphe.extension.music.patches.jam;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;

/**
 * YouTube serves song artwork as a 1280x720 canvas with the square cover centered.
 * The native player fits artwork into its own square, so keeping the canvas adds a
 * second set of black bars. Crop to the square the player would show anyway.
 */
public final class CarTrackArtwork {
    public static Bitmap square(Bitmap source) {
        if (source == null) return null;
        int width = source.getWidth(), height = source.getHeight();
        int side = Math.min(width, height);
        if (width == height || side < 16) return source;
        try {
            return Bitmap.createBitmap(source, (width - side) / 2, (height - side) / 2, side, side);
        } catch (RuntimeException ignored) {
            return source;
        }
    }

    /** Crops already-downloaded artwork once; square files return without re-encoding. */
    public static void normalize(File file) {
        if (file == null || !file.isFile() || file.length() == 0) return;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        int width = bounds.outWidth, height = bounds.outHeight;
        if (width <= 0 || height <= 0 || Math.abs(width - height) < 8) return;
        Bitmap bitmap = BitmapFactory.decodeFile(file.getAbsolutePath());
        if (bitmap == null) return;
        try {
            Bitmap cropped = square(bitmap);
            if (cropped == bitmap) return;
            File temporary = new File(file.getParentFile(), file.getName() + ".part");
            try (FileOutputStream out = new FileOutputStream(temporary)) {
                if (!cropped.compress(Bitmap.CompressFormat.JPEG, 92, out)) { temporary.delete(); return; }
            }
            if (!temporary.renameTo(file)) temporary.delete();
        } catch (Exception ignored) {
            // Artwork is optional; a failed crop must never break playback.
        }
    }

    public static void normalizeAll(File directory) {
        File[] files = directory == null ? null : directory.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName();
            if (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png")) normalize(file);
        }
    }

    private CarTrackArtwork() { }
}
