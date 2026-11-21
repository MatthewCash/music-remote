package app.morphe.extension.music.patches.jam;

/** Crop only non-square YouTube thumbnail fallbacks; genuine square artwork is untouched. */
public final class CoverCrop {
    public static int[] bounds(int width, int height, int[] pixels) {
        if (width <= 0 || height <= 0 || pixels.length != width * height) throw new IllegalArgumentException("Invalid bitmap");
        if (width == height) return new int[] {0, 0, width, height};
        int top = 0, bottom = height;
        while (top < height / 3 && blackRow(width, pixels, top)) top++;
        while (bottom > height * 2 / 3 && blackRow(width, pixels, bottom - 1)) bottom--;
        // Letterboxing has matching black borders. Don't mistake a dark sky/floor for padding.
        if (top < 2 || height - bottom < 2 || Math.abs(top - (height - bottom)) > 2) { top = 0; bottom = height; }
        int size = Math.min(width, bottom - top);
        return new int[] {(width - size) / 2, top + (bottom - top - size) / 2, size, size};
    }
    private static boolean blackRow(int width, int[] pixels, int y) {
        int dark = 0;
        for (int x = 0; x < width; x++) {
            int p = pixels[y * width + x];
            if (((p >> 16) & 255) <= 20 && ((p >> 8) & 255) <= 20 && (p & 255) <= 20) dark++;
        }
        return dark >= width * 0.98;
    }
    private CoverCrop() {}
}
