#!/usr/bin/env python3
"""Integrate an optional custom lyrics manager; leave the base checkout unchanged."""
from pathlib import Path
import sys

def install(target):
    path = Path(target) / 'extensions/music/src/main/java/app/morphe/extension/music/patches/lyrics/LyricsManager.java'
    if not path.exists():
        return
    bridge = 'app.morphe.extension.music.patches.jam.RemoteLyricsSession'
    active = 'app.morphe.extension.music.patches.jam.DesktopRemote.active()'
    # Provider fallbacks and panel actions must use the same presentation identity.
    for source in path.parent.rglob('*.java'):
        if source == path:
            continue
        content = source.read_text()
        if bridge not in content:
            content = content.replace('VideoInformation.getVideoId()', f'{bridge}.videoId(VideoInformation.getVideoId())')
            content = content.replace('VideoInformation.getVideoTime()', f'{bridge}.position(VideoInformation.getVideoTime())')
        if source.name == 'LyricsPanelView.java':
            duration = f'{bridge}.duration(VideoInformation.getVideoLength())'
            if duration not in content:
                content = content.replace('VideoInformation.getVideoLength()', duration)
            content = content.replace('VideoInformation.seekTo(', f'{bridge}.seekTo(')
            transition = '        buttonRow.setLayoutTransition(buttonTransition);'
            pinned = f'''        // Highlight/line remeasurement must not animate the pinned controls.
        if (!{active}) buttonRow.setLayoutTransition(buttonTransition);'''
            stable = '''        // Keep pinned controls stable during browse and lyrics remeasurement,
        // including local playback and narrow-to-split window transitions.
        buttonRow.setLayoutTransition(null);'''
            if stable not in content:
                if pinned in content:
                    content = content.replace(pinned, stable)
                elif content.count(transition) == 1:
                    content = content.replace(transition, stable)
                else:
                    raise RuntimeError('Custom lyrics toolbar transition anchor changed')
            layout_anchor = '''        }
    }

    private int restoreAnchorIndex(int preserveIndex) {'''
            layout_repair = '''        }
    }

    private boolean lyricsLayoutPending;
    private int lyricsLayoutRetryCount;
    private int lyricsLayoutLogGeneration = -1;
    private boolean lyricsLayoutLogWasBroken;
    private static final int MAX_LYRICS_LAYOUT_RETRIES = 4;

    private static void forceLyricsLayout(View view) {
        view.forceLayout();
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) forceLyricsLayout(group.getChildAt(i));
        }
    }

    private void requestLyricsLayout() {
        lyricsLayoutRetryCount = 0;
        scheduleLyricsLayout(0);
    }

    private void scheduleLyricsLayout(long delayMs) {
        if (lyricsLayoutPending) return;
        lyricsLayoutPending = true;
        postDelayed(() -> {
            lyricsLayoutPending = false;
            if (!isAttachedToWindow() || lineRows.isEmpty()) return;
            View row = lineRows.get(0);
            View probeRow = row;
            int visibleRows = 0;
            int maxRowWidth = 0;
            boolean visibleRowUnlaid = false;
            for (View candidate : lineRows) {
                if (candidate.getVisibility() == VISIBLE) {
                    visibleRows++;
                    if (probeRow == row) probeRow = candidate;
                    if (candidate.getWidth() == 0 || candidate.getHeight() == 0) visibleRowUnlaid = true;
                }
                maxRowWidth = Math.max(maxRowWidth, candidate.getWidth());
            }
            int generation = buildGeneration.get();
            if (!visibleRowUnlaid && generation == lyricsLayoutLogGeneration
                    && !lyricsLayoutLogWasBroken) return;
            lyricsLayoutLogGeneration = generation;
            lyricsLayoutLogWasBroken = visibleRowUnlaid;
            android.util.Log.d("MusicRemoteLyrics", "Remeasure panel=" + getWidth() + "x" + getHeight()
                    + " scrollView=" + scrollView.getWidth() + "x" + scrollView.getHeight()
                    + " container=" + linesContainer.getWidth() + "x" + linesContainer.getHeight()
                    + " rows=" + lineRows.size() + " visible=" + visibleRows + " maxWidth=" + maxRowWidth
                    + " first=" + probeRow.getWidth() + "x" + probeRow.getHeight()
                    + " firstVisibility=" + probeRow.getVisibility() + " attached=" + isAttachedToWindow()
                    + " scroll=" + scrollView.getScrollY());
            if (!visibleRowUnlaid) return;
            forceLyricsLayout(linesContainer);
            scrollView.forceLayout();
            requestLayout();
            if (visibleRowUnlaid && lyricsLayoutRetryCount++ < MAX_LYRICS_LAYOUT_RETRIES) {
                scheduleLyricsLayout(50L * lyricsLayoutRetryCount);
            } else if (visibleRowUnlaid && linesContainer.getWidth() > 0) {
                // Rerun LinearLayout's own row measurement and placement; never assign
                // child coordinates individually because variable-height rows can overlap.
                int width = linesContainer.getWidth();
                linesContainer.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                linesContainer.layout(linesContainer.getLeft(), linesContainer.getTop(),
                        linesContainer.getLeft() + width,
                        linesContainer.getTop() + linesContainer.getMeasuredHeight());
            }
        }, delayMs);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w != oldw || h != oldh) requestLyricsLayout();
    }

    private int restoreAnchorIndex(int preserveIndex) {'''
            if layout_repair not in content:
                legacy_marker = '    private boolean lyricsLayoutPending;'
                legacy_signature = '    private int restoreAnchorIndex(int preserveIndex) {'
                legacy_start = content.find(legacy_marker)
                if legacy_start >= 0 and content.count(legacy_signature) == 1:
                    replace_start = content.rfind('        }\n', 0, legacy_start)
                    replace_end = content.index(legacy_signature, legacy_start)
                    content = (content[:replace_start] + layout_repair
                               + content[replace_end + len(legacy_signature):])
                else:
                    if content.count(layout_anchor) != 1:
                        raise RuntimeError('Custom lyrics content layout anchor changed')
                    content = content.replace(layout_anchor, layout_repair)
            builder_anchor = '''                        startRowHeightAnimation(resizes, true, revealTask);
                    }
                });'''
            builder_repair = '''                        startRowHeightAnimation(resizes, true, revealTask);
                    }
                    requestLyricsLayout();
                });'''
            if builder_repair not in content:
                if content.count(builder_anchor) != 1:
                    raise RuntimeError('Custom lyrics asynchronous builder anchor changed')
                content = content.replace(builder_anchor, builder_repair)
            # Tapping the line that is already highlighted leaves highlightedIndex unchanged,
            # so seekPending used to stay true and permanently stop auto-scrolling.
            if 'SEEK_CONFIRM_TIMEOUT_MILLISECONDS' not in content:
                seek_constant = '    private static final long MANUAL_SCROLL_PAUSE_MILLISECONDS = 5000;'
                seek_constant_repair = seek_constant + '''

    /** A tap on the already active line never changes the index; bound how long it blocks auto-scroll. */
    private static final long SEEK_CONFIRM_TIMEOUT_MILLISECONDS = 2000;'''
                seek_field = '    private boolean seekPending;'
                seek_field_repair = '''    private boolean seekPending;

    private long seekPendingUntilUptimeMs;'''
                seek_click = '''                    userScrollUntilUptimeMs = 0;
                    seekPending = true;'''
                seek_click_repair = '''                    userScrollUntilUptimeMs = 0;
                    seekPending = true;
                    seekPendingUntilUptimeMs = SystemClock.uptimeMillis()
                            + SEEK_CONFIRM_TIMEOUT_MILLISECONDS;'''
                seek_scroll = '    private void scrollAnchorIntoView(int anchor, boolean lineChanged) {'
                seek_scroll_repair = '''    /**
     * A tap on the line that is already active does not change highlightedIndex, so the
     * pending seek could otherwise block auto-scrolling for the rest of the track.
     */
    private boolean seekStillPending() {
        if (!seekPending) {
            return false;
        }
        if (SystemClock.uptimeMillis() < seekPendingUntilUptimeMs) {
            return true;
        }
        seekPending = false;
        return false;
    }

''' + seek_scroll
                for before, after, label in [
                    (seek_constant, seek_constant_repair, 'seek timeout constant'),
                    (seek_field, seek_field_repair, 'seek timeout field'),
                    (seek_click, seek_click_repair, 'seek timeout click'),
                    (seek_scroll, seek_scroll_repair, 'seek timeout scroll'),
                ]:
                    if content.count(before) != 1:
                        raise RuntimeError(f'Custom lyrics {label} anchor changed')
                    content = content.replace(before, after)
                seek_pending_guard = '''        if (seekPending) {
            return;
        }'''
                seek_guard_repair = '''        if (seekStillPending()) {
            return;
        }'''
                seek_predraw = '|| seekPending) {'
                if content.count(seek_pending_guard) != 1 or content.count(seek_predraw) != 1:
                    raise RuntimeError('Custom lyrics seek guard anchor changed')
                content = content.replace(seek_pending_guard, seek_guard_repair)
                content = content.replace(seek_predraw, '|| seekStillPending()) {')
            anchor = '                    if (state != LyricsManager.State.ERROR && showTranscribePrompt()) {'
            replacement = f'''                    if ({active}) {{
                        // Native fallback can still belong to the paused local song.
                        hideTranscribePrompt();
                        showOnlyRefreshButton();
                        setOverlayVisible(true);
                    }} else if (state != LyricsManager.State.ERROR && showTranscribePrompt()) {{'''
            if replacement not in content:
                if content.count(anchor) != 1:
                    raise RuntimeError('Custom lyrics fallback anchor changed')
                content = content.replace(anchor, replacement)
        if source.name == 'LyricsPanelInstaller.java' and 'public static void ensureRemoteLyricsPanel()' not in content:
            anchor = '    private static boolean install() {'
            replacement = '''    /** Repair a replaced remote panel without refreshing an intact overlay. */
    public static void ensureRemoteLyricsPanel() {
        if (!Settings.LYRICS_ENABLED.get() || !isLyricsPanelOpen()) return;
        Activity activity = Utils.getActivity();
        if (activity == null) return;
        ViewGroup panel = findLyricsPanelContent(activity.getWindow().getDecorView());
        if (panel == null) return;
        LyricsPanelView existing = panelReference.get();
        if (existing != null && existing.getParent() == panel) return;
        install();
    }

    private static boolean install() {'''
            if content.count(anchor) != 1:
                raise RuntimeError('Custom lyrics panel repair anchor changed')
            content = content.replace(anchor, replacement)
        source.write_text(content)
    text = path.read_text()
    clock_anchor = '    private long computeExpectedPositionMs() {'
    clock_override = clock_anchor + f'\n        if ({active}) return {bridge}.position(0);'
    if clock_override not in text:
        if text.count(clock_anchor) != 1:
            raise RuntimeError('Custom lyrics clock anchor changed')
        text = text.replace(clock_anchor, clock_override)
    if 'public void remoteUpdate(' in text:
        old = '        if (!video.equals(remoteIdentity)) {'
        new = '        String key = video + "\\n" + title + "\\n" + artist;\n        if (!key.equals(remoteIdentity)) {'
        if old in text:
            text = text.replace(old, new).replace('            remoteIdentity = video;', '            remoteIdentity = key;')
        path.write_text(text)
        return
    text = text.replace('VideoInformation.getVideoId()', f'{bridge}.videoId(VideoInformation.getVideoId())')
    text = text.replace('VideoInformation.getVideoTime()', f'{bridge}.position(VideoInformation.getVideoTime())')
    def replace(before, after):
        nonlocal text
        if text.count(before) != 1:
            raise RuntimeError(f'Custom lyrics anchor changed: {before}')
        text = text.replace(before, after)
    replace('    public void onSetMetadata(@Nullable MediaMetadata metadata) {', f'''    public void onSetMetadata(@Nullable MediaMetadata metadata) {{
        remoteLocalMetadata = metadata;
        if ({active}) return;''')
    replace('    public void onSetPlaybackState(@Nullable PlaybackState playbackState) {', f'''    public void onSetPlaybackState(@Nullable PlaybackState playbackState) {{
        if ({active}) return;''')
    replace('    public void onDisplayedTrackChanged(@Nullable String title, @Nullable String artist, @Nullable Uri mediaUri) {', f'''    public void onDisplayedTrackChanged(@Nullable String title, @Nullable String artist, @Nullable Uri mediaUri) {{
        if ({active}) return;''')
    replace('    public void reloadCurrentTrack() {', '''    private MediaMetadata remoteLocalMetadata;
    private String remoteIdentity = "";

    /** Remote presentation does not update VideoInformation or the local audio session. */
    public void remoteUpdate(String video, String title, String artist, long duration,
                             long position, boolean remotePlaying) {
        Utils.verifyOnMainThread();
        String key = video + "\\n" + title + "\\n" + artist;
        if (!key.equals(remoteIdentity)) {
            if (remoteIdentity.isEmpty()) remoteLocalMetadata = currentMetadata;
            remoteIdentity = key;
            cancelPendingTrack();
            unconfirmedVideoId = null;
            rebindingGeneration++;
            requestId.incrementAndGet();
            cancelPendingFetches();
            setState(State.NOT_FOUND, null);
            currentMetadata = new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, duration).build();
            loadTrackOf(currentMetadata);
            ensureLoadedForCurrentVideo();
        }
        playing = remotePlaying;
        playbackSpeed = 1f;
        updateSample(position, SystemClock.uptimeMillis());
        if (!playing) stopFrameCallback();
    }

    public void remoteRestore() {
        remoteIdentity = "";
        requestId.incrementAndGet();
        cancelPendingFetches();
        setState(State.NOT_FOUND, null);
        currentMetadata = remoteLocalMetadata;
        if (currentMetadata != null) loadTrackOf(currentMetadata);
    }

    public void reloadCurrentTrack() {''')
    path.write_text(text)

if __name__ == '__main__':
    install(sys.argv[1])
