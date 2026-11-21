package app.morphe.extension.music.patches.jam;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.ImageView;
import app.morphe.extension.shared.Logger;
import app.morphe.extension.shared.Utils;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Bounded per-row covers; no global now-playing bitmap and no touch handling. */
public final class RemoteCarouselArtwork {
    public interface Aspect {
        void patch_remoteAspect(float ratio);
    }

    private static final Map<ImageView, Binding> bindings = new WeakHashMap<>();
    // Accessed only on the UI thread; decoding/network work is off-thread.
    private static final Map<String, Bitmap> cache = new LinkedHashMap<String, Bitmap>(8, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Bitmap> entry) { return size() > 8; }
    };
    private static final Map<String, List<WeakReference<ImageView>>> pending = new LinkedHashMap<>();
    private static final ExecutorService loader = Executors.newFixedThreadPool(2);

    private static final class Binding {
        final String source;
        Bitmap bitmap;
        Binding(String source, Bitmap bitmap) { this.source = source; this.bitmap = bitmap; }
    }

    private static ImageView image(View root) {
        if (root instanceof ImageView) return (ImageView) root;
        // GmsCore package-name spoofing can make getIdentifier(..., context.package)
        // miss repackaged resource IDs. A holder has a tiny, bounded view tree.
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                ImageView found = image(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void paint(ImageView view, Binding binding) {
        view.setImageBitmap(binding.bitmap);
    }

    /** The native page loader must not race the prepared per-row cover loader. */
    public static boolean owns(ImageView view) {
        return DesktopRemote.active() && bindings.containsKey(view);
    }

    public static void bind(View root, int index) {
        ImageView view = image(root);
        if (view == null) return;
        if (!DesktopRemote.active()) { bindings.remove(view); return; }
        String source = JamMirror.carouselThumbnail(index);
        Binding previous = bindings.get(view);
        if (previous != null && previous.source.equals(source)) { layout(view); return; }
        Binding binding = new Binding(source, cache.get(source));
        bindings.put(view, binding);
        paint(view, binding); // Never show a recycled row or padded native fallback.
        layout(view);
        if (source.isEmpty() || cache.containsKey(source)) return;
        List<WeakReference<ImageView>> waiting = pending.get(source);
        if (waiting != null) { waiting.add(new WeakReference<>(view)); return; }
        waiting = new ArrayList<>();
        waiting.add(new WeakReference<>(view));
        pending.put(source, waiting);
        loader.execute(() -> {
            Bitmap result = null;
            try {
                byte[] bytes = RemoteCover.load(source);
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
                if (options.outWidth <= 0 || options.outHeight <= 0 || options.outWidth > 8192 || options.outHeight > 8192)
                    throw new IllegalArgumentException("Invalid carousel artwork size");
                options.inJustDecodeBounds = false;
                options.inSampleSize = Math.max(1, Math.max(options.outWidth, options.outHeight) / 1024);
                result = RemoteCover.prepare(BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options), source);
            } catch (Exception error) {
                Logger.printInfo(() -> "Remote carousel artwork unavailable", error);
            }
            Bitmap decoded = result;
            Utils.runOnMainThread(() -> {
                cache.put(source, decoded);
                List<WeakReference<ImageView>> views = pending.remove(source);
                if (views == null) return;
                for (WeakReference<ImageView> ref : views) {
                    ImageView target = ref.get();
                    Binding current = target == null ? null : bindings.get(target);
                    if (!DesktopRemote.active() || current == null || !current.source.equals(source)) continue;
                    current.bitmap = decoded;
                    paint(target, current);
                    layout(target);
                }
            });
        });
    }

    static Bitmap choose(ImageView view, Bitmap nativeBitmap) {
        if (!DesktopRemote.active()) return nativeBitmap;
        Binding binding = bindings.get(view);
        return binding == null ? null : binding.bitmap;
    }

    /** Replace the native video's ratio before it is written, avoiding a relayout round-trip. */
    public static float ratio(View root, float local) {
        if (!DesktopRemote.active()) return local;
        ImageView view = image(root);
        Binding binding = view == null ? null : bindings.get(view);
        Bitmap bitmap = binding == null ? null : binding.bitmap;
        return bitmap == null ? 1f : (float) bitmap.getWidth() / bitmap.getHeight();
    }

    /** Called after native geometry writes, including transitions into carousel mode. */
    public static void layout(View root) {
        if (!DesktopRemote.active()) return;
        ImageView view = image(root);
        if (view == null) return;
        float ratio = ratio(view, 1f);
        if (view.getScaleType() != ImageView.ScaleType.FIT_CENTER) view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        for (View node = view; node != null;) {
            if (node instanceof Aspect) { ((Aspect) node).patch_remoteAspect(ratio); break; }
            ViewParent parent = node.getParent();
            node = parent instanceof View ? (View) parent : null;
        }
    }

    private RemoteCarouselArtwork() {}
}
