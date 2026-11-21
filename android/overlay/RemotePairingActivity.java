package app.morphe.extension.music.patches.jam;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Local-only camera scanner. No Play Services, image uploads, files, or exported intents. */
@SuppressWarnings("deprecation")
public final class RemotePairingActivity extends Activity implements SurfaceHolder.Callback, Camera.PreviewCallback {
    private SurfaceView preview;
    private Camera camera;
    private boolean resumed, surfaceReady, confirming;
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout layout = new LinearLayout(this); layout.setOrientation(LinearLayout.VERTICAL);
        TextView instructions = new TextView(this);
        instructions.setText("Scan the pairing QR in the desktop extension.\nCamera images stay on this phone. You'll confirm the PC address before saving.");
        instructions.setPadding(24, 24, 24, 24);
        layout.addView(instructions);
        preview = new SurfaceView(this); preview.getHolder().addCallback(this);
        layout.addView(preview, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(layout);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.CAMERA}, 9863);
    }
    @Override protected void onResume() { super.onResume(); resumed = true; openCamera(); }
    @Override protected void onPause() { resumed = false; closeCamera(); super.onPause(); }
    @Override protected void onDestroy() { decoder.shutdownNow(); super.onDestroy(); }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != 9863) return;
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) openCamera();
        else fail("Camera permission was not granted. You can still enter the PC address and token manually.");
    }
    @Override public void surfaceCreated(SurfaceHolder holder) { surfaceReady = true; openCamera(); }
    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        closeCamera(); openCamera();
    }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { surfaceReady = false; closeCamera(); }

    private void openCamera() {
        if (!resumed || !surfaceReady || confirming || camera != null
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            int id = -1;
            Camera.CameraInfo info = new Camera.CameraInfo();
            for (int i = 0; i < Camera.getNumberOfCameras(); i++) {
                Camera.getCameraInfo(i, info);
                if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) { id = i; break; }
            }
            if (id < 0) throw new IllegalStateException("No rear camera");
            camera = Camera.open(id);
            camera.setErrorCallback((error, source) -> runOnUiThread(() -> {
                if (camera == source && resumed) fail("Camera became unavailable. Close the scanner and try again, or enter the pairing details manually.");
            }));
            Camera.Parameters params = camera.getParameters();
            Camera.Size chosen = null;
            for (Camera.Size size : params.getSupportedPreviewSizes()) {
                if (size.width <= 1280 && size.height <= 960 && (chosen == null || size.width * size.height > chosen.width * chosen.height)) chosen = size;
            }
            if (chosen != null) params.setPreviewSize(chosen.width, chosen.height);
            params.setPreviewFormat(android.graphics.ImageFormat.NV21);
            if (params.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                params.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            camera.setParameters(params);
            int rotation = getWindowManager().getDefaultDisplay().getRotation();
            int degrees = rotation == Surface.ROTATION_90 ? 90 : rotation == Surface.ROTATION_180 ? 180 : rotation == Surface.ROTATION_270 ? 270 : 0;
            camera.setDisplayOrientation((info.orientation - degrees + 360) % 360);
            camera.setPreviewDisplay(preview.getHolder());
            camera.startPreview(); camera.setOneShotPreviewCallback(this);
        } catch (Exception error) { closeCamera(); fail("Could not open the camera. Enter the PC address/token manually instead."); }
    }
    private void closeCamera() {
        if (camera == null) return;
        Camera previous = camera; camera = null;
        try { previous.setPreviewCallback(null); previous.stopPreview(); } catch (RuntimeException ignored) { }
        try { previous.release(); } catch (RuntimeException ignored) { }
    }
    @Override public void onPreviewFrame(byte[] data, Camera source) {
        if (source != camera || !resumed || confirming) return;
        final Camera.Size size;
        try { size = source.getParameters().getPreviewSize(); }
        catch (RuntimeException error) { fail("Camera became unavailable. Enter the pairing details manually instead."); return; }
        decoder.execute(() -> {
            RemotePairing pairing = null;
            boolean invalid = false;
            try {
                String text = RemotePairing.decode(data, size.width, size.height);
                try { pairing = RemotePairing.parse(text); } catch (Exception error) { invalid = true; }
            } catch (Exception ignored) { /* No QR in this frame. */ }
            final RemotePairing found = pairing;
            final boolean rejected = invalid;
            runOnUiThread(() -> {
                if (!resumed || camera != source || isFinishing()) return;
                if (found != null) confirm(found);
                else if (rejected) fail("This isn't a supported Music Remote pairing QR. Generate one in the desktop extension.");
                else preview.postDelayed(() -> {
                    if (resumed && camera == source) try { source.setOneShotPreviewCallback(this); }
                    catch (RuntimeException error) { fail("Camera became unavailable. Enter the pairing details manually instead."); }
                }, 150);
            });
        });
    }
    private void confirm(RemotePairing pairing) {
        confirming = true; closeCamera();
        new AlertDialog.Builder(this).setTitle("Pair with this PC?")
                .setMessage(pairing.url + "\n\nOnly continue if this is your PC. The pairing secret grants desktop control. Use trusted Wi-Fi or a VPN; plain WS is not encrypted.")
                .setNegativeButton("Cancel", (dialog, which) -> finish())
                .setPositiveButton("Save pairing", (dialog, which) -> {
                    DesktopRemote.savePairing(this, pairing.url, pairing.token);
                    finish();
                }).setOnCancelListener(dialog -> finish()).show();
    }
    private void fail(String text) {
        if (confirming || isFinishing()) return;
        confirming = true; closeCamera();
        new AlertDialog.Builder(this).setTitle("Pairing scanner").setMessage(text)
                .setPositiveButton("Close", (dialog, which) -> finish()).setOnCancelListener(dialog -> finish()).show();
    }
}
