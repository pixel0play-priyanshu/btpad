package com.priyanshu.btpad;

import android.os.Handler;
import android.os.Looper;
import android.view.Choreographer;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/**
 * Physical-feeling trackpad gesture engine.
 * Structure from Claude's TrackpadEngine (tap-and-a-half drag, centroid
 * rebasing, three-finger shortcuts), constants and signal chain per
 * Antigravity's spec:
 *   TAP 180ms, DOUBLE_TAP_WINDOW 210ms, MOVE_SLOP 4.5dp, TAP_SLOP 8dp,
 *   scroll friction 0.945/16ms, velocity EMA alpha 0.38,
 *   accel gain 0.85 -> 3.40, knee 110mm/s, exponent 0.62, 7.2 counts/mm.
 * Reports are coalesced per Choreographer frame with sub-pixel residuals
 * carried and +-127 clamping carried into the next frame.
 */
public class TrackpadEngine implements Choreographer.FrameCallback {
    static final long TAP_MS = 180;
    static final long DOUBLE_TAP_WINDOW_MS = 210;
    static final long MULTI_TAP_MS = 250;
    static final float MOVE_SLOP_DP = 4.5f;
    static final float TAP_SLOP_DP = 8f;
    static final float SWIPE_DP = 50f;
    static final float SCROLL_STEP_DP = 14f;        // finger dp per wheel tick
    static final float SCROLL_FRICTION = 0.945f;    // velocity kept per 16ms
    static final float EMA_ALPHA = 0.38f;
    static final float GAIN_MIN = 0.85f, GAIN_MAX = 3.40f;
    static final float GAIN_KNEE_MM_S = 110f, GAIN_EXP = 0.62f;
    static final float COUNTS_PER_MM = 7.2f;
    static final float FLING_MIN_DP_MS = 0.12f, FLING_STOP_DP_MS = 0.03f;

    public float sensitivity = 1.0f;
    public float scrollSpeed = 1.0f;
    public boolean naturalScroll = true;
    public boolean momentumEnabled = true;
    public boolean doubleTapDrag = true;
    public boolean dragLock = false;
    public boolean hostAndroid = false;  // three-finger shortcut dialect
    public int hostProfile = Prefs.HOST_IOS;
    public boolean hostWindows = false;  // near-linear gain, Win shortcuts
    public int panMode = Prefs.PAN_SHIFT; // effective transport, set by applyPrefs
    public boolean threeFingerNav = false;
    public boolean edgeScrollEnabled = true;
    public boolean edgeScrollHEnabled = true;  // bottom strip (v3.4)
    public boolean holdSlideEnabled = true;    // hold + slide drag (v3.4)
    public boolean pinchZoomEnabled = true;
    static final float EDGE_STRIP_DP = 36f;
    static final float PINCH_STEP_DP = 26f;   // span change per zoom step
    public int quarterTurns = 0;   // clockwise axis rotation: 0,1,2,3

    /** Tactile events; MainActivity routes these into Haptics (settings-aware). */
    public interface HapticSink {
        void click(View v); void rightClick(View v);
        void dragStart(); void dragEnd(); void scrollTicks(int ticks);
    }
    private HapticSink haptics;
    public void setHaptics(HapticSink h) { haptics = h; }

    public interface Listener {
        void onState(boolean dragging, boolean tapPending);
        default void onGesture(String badge) {}
    }
    private String gestureBadge = "";
    private void setGesture(GestureTable.Gesture g) {
        String b = g == null ? "" : g.badge;
        if (!b.equals(gestureBadge)) {
            gestureBadge = b;
            if (listener != null) listener.onGesture(b);
        }
    }
    private Listener listener;
    public void setListener(Listener l) { listener = l; }

    private final HidOut out;
    private final float density;
    private final float xdpi;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private int maxFingers;
    private long downTime, lastT, scrollT, frameT;
    private float startX, startY, lastX, lastY;      // dp, centroid
    private boolean moved, tapValid = true;
    private boolean pendingUp, secondTap, dragging, flinging, stoppedFling, touching;
    private float velX, velY;                        // dp/ms, EMA
    private float speedEma;                          // mm/s, EMA for accel gain
    // Coalesced output accumulators (counts / wheel ticks), residuals carried.
    private float accX, accY, accWheel, accPan;
    private int scrollAxis = 0;              // 0 undecided, 1 vertical, 2 horizontal
    private float scrollTravelX, scrollTravelY;
    private float scrollSumX, scrollSumY;
    private boolean dragLockHolding = false;
    // Two-finger mode lock: 0 undecided, 1 scroll, 2 pinch (per gesture).
    private int twoFingerMode = 0;
    private float spanStart, spanLast, pinchAcc;
    private boolean edgeMode = false;
    private int edgeAxis = 0;   // 1 = right strip (vertical), 2 = bottom strip (horizontal)
    // Hold-and-slide (v3.4): finger 1 held still >=250ms, finger 2 slides
    // with button 1 held down, like holding a mouse button and moving it.
    private boolean holdSlide = false, holdSlideEnded = false;
    private int holderId = -1, sliderId = -1;
    private float sliderLastX, sliderLastY;   // dp
    private long sliderLastT;
    private final Runnable releaseDragLock;
    private boolean framePosted;

    private final Runnable releaseTap;

    public TrackpadEngine(HidOut out, float density, float xdpi) {
        this.out = out;
        this.density = density;
        this.xdpi = xdpi > 0 ? xdpi : density * 160f;
        this.releaseTap = () -> {
            pendingUp = false;
            out.button(1, false);
            notifyState();
        };
        this.releaseDragLock = () -> {
            dragLockHolding = false;
            out.button(1, false);
            if (haptics != null) haptics.dragEnd();
            notifyState();
        };
    }

    public void setHostProfile(int profile) {
        hostProfile = profile;
        hostAndroid = profile == Prefs.HOST_ANDROID;
        hostWindows = profile == Prefs.HOST_WINDOWS;
    }

    /** Pointer gain. Windows already applies its own acceleration
     *  ("Enhance pointer precision"), so BTPad stays near-linear there
     *  at 0.9x sensitivity to avoid double-acceleration; other hosts
     *  keep the full 0.85 -> 3.40 curve. */
    private float gain() {
        float s = Math.min(1f, speedEma / GAIN_KNEE_MM_S);
        if (hostWindows)
            return (0.85f + 0.35f * (float) Math.pow(s, 0.9f)) * sensitivity * 0.9f;
        return (GAIN_MIN + (GAIN_MAX - GAIN_MIN) * (float) Math.pow(s, GAIN_EXP))
                * sensitivity;
    }

    public void setQuarterTurns(int q) {
        quarterTurns = ((q % 4) + 4) % 4;
        accX = accY = accWheel = accPan = 0;
    }

    /** Rotate a delta clockwise by quarterTurns (screen coords, y down). */
    private float[] rotate(float x, float y) {
        switch (quarterTurns) {
            case 1: return new float[]{-y, x};
            case 2: return new float[]{-x, -y};
            case 3: return new float[]{y, -x};
            default: return new float[]{x, y};
        }
    }

    private void notifyState() {
        if (listener != null) listener.onState(dragging, pendingUp);
    }

    public boolean onTouch(View v, MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                stoppedFling = flinging;
                stopFling();
                scrollAxis = 0; scrollTravelX = scrollTravelY = 0;
                scrollSumX = scrollSumY = 0;
                if (dragLockHolding) {
                    // Re-grabbed inside the drag-lock grace window: keep dragging.
                    handler.removeCallbacks(releaseDragLock);
                    dragLockHolding = false;
                    dragging = true;
                    secondTap = true;   // lift ends the drag via finish()
                    notifyState();
                }
                touching = true;
                holdSlide = false; holdSlideEnded = false;
                holderId = e.getPointerId(0); sliderId = -1;
                edgeAxis = 0;
                if (edgeScrollEnabled && v.getWidth() > 0
                        && e.getX() > v.getWidth() - EDGE_STRIP_DP * density)
                    edgeAxis = 1;
                else if (edgeScrollHEnabled && v.getHeight() > 0
                        && e.getY() > v.getHeight() - EDGE_STRIP_DP * density)
                    edgeAxis = 2;
                edgeMode = edgeAxis != 0;
                if (edgeMode) setGesture(edgeAxis == 1
                    ? GestureTable.EDGE : GestureTable.EDGE_H);
                downTime = e.getEventTime();
                maxFingers = 1;
                moved = false;
                tapValid = true;
                speedEma = 0;
                // Button still held from the previous tap: this touch either
                // drags (move) or completes a double click (quick lift).
                if (!dragging) secondTap = pendingUp;
                if (pendingUp) { handler.removeCallbacks(releaseTap); pendingUp = false; }
                rebase(e, -1);
                ensureFrameLoop();
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (holdSlideEnabled && !edgeMode && !dragging && !secondTap
                        && e.getPointerCount() == 2 && !moved
                        && e.getEventTime() - downTime >= 250) {
                    // Finger 1 held still, finger 2 landed: button down,
                    // finger 2 now drags. Distinct from 2-finger tap/scroll
                    // (those land together / move together).
                    holdSlide = true;
                    dragging = true;
                    tapValid = false;
                    int ni = e.getActionIndex();
                    sliderId = e.getPointerId(ni);
                    sliderLastX = e.getX(ni) / density;
                    sliderLastY = e.getY(ni) / density;
                    sliderLastT = e.getEventTime();
                    flush();
                    out.button(1, true);
                    setGesture(GestureTable.HOLD_SLIDE);
                    if (haptics != null) haptics.dragStart();
                    notifyState();
                    maxFingers = Math.max(maxFingers, e.getPointerCount());
                    break;
                }
                if (e.getPointerCount() == 2) {
                    scrollAxis = 0; scrollTravelX = scrollTravelY = 0;
                    scrollSumX = scrollSumY = 0;
                    velX = velY = 0;
                    twoFingerMode = 0;
                    spanStart = spanLast = spanDp(e, -1);
                    pinchAcc = 0;
                    edgeMode = false; edgeAxis = 0;
                }
                if (secondTap) { flush(); out.button(1, false); secondTap = false; dragging = false; notifyState(); }
                maxFingers = Math.max(maxFingers, e.getPointerCount());
                rebase(e, -1);
                break;
            case MotionEvent.ACTION_POINTER_UP:
                if (holdSlide) {
                    endHoldSlide();
                    holdSlideEnded = true;  // ignore rest until all fingers up
                }
                rebase(e, e.getActionIndex());
                break;
            case MotionEvent.ACTION_MOVE:
                if (holdSlide) { sampleSlider(e); break; }
                if (holdSlideEnded) break;
                for (int i = 0; i < e.getHistorySize(); i++)
                    sample(centroid(e, -1, i), spanDp(e, i), e.getHistoricalEventTime(i));
                sample(centroid(e, -1, -1), spanDp(e, -1), e.getEventTime());
                break;
            case MotionEvent.ACTION_UP:
                touching = false;
                finish(v, e.getEventTime());
                break;
            case MotionEvent.ACTION_CANCEL:
                touching = false;
                cancel();
                break;
        }
        return true;
    }

    /** Release everything gesture-side (pause / cancel / disconnect). */
    public void cancel() {
        handler.removeCallbacks(releaseTap);
        handler.removeCallbacks(releaseDragLock);
        if (secondTap || pendingUp || dragging || dragLockHolding || holdSlide)
            out.button(1, false);
        secondTap = pendingUp = dragging = dragLockHolding = false;
        holdSlide = false; holdSlideEnded = false; holderId = sliderId = -1;
        twoFingerMode = 0; edgeMode = false; edgeAxis = 0;
        setGesture(null);
        stopFling();
        accX = accY = accWheel = accPan = 0;
        notifyState();
    }

    private float[] centroid(MotionEvent e, int skip, int hist) {
        float x = 0, y = 0;
        int n = 0;
        for (int i = 0; i < e.getPointerCount(); i++) {
            if (i == skip) continue;
            x += hist < 0 ? e.getX(i) : e.getHistoricalX(i, hist);
            y += hist < 0 ? e.getY(i) : e.getHistoricalY(i, hist);
            n++;
        }
        if (n == 0) n = 1;
        return new float[]{x / n / density, y / n / density};   // dp
    }

    private float spanDp(MotionEvent e, int hist) {
        if (e.getPointerCount() < 2) return 0;
        float x0 = hist < 0 ? e.getX(0) : e.getHistoricalX(0, hist);
        float y0 = hist < 0 ? e.getY(0) : e.getHistoricalY(0, hist);
        float x1 = hist < 0 ? e.getX(1) : e.getHistoricalX(1, hist);
        float y1 = hist < 0 ? e.getY(1) : e.getHistoricalY(1, hist);
        return (float) Math.hypot(x1 - x0, y1 - y0) / density;
    }

    /** Finger count changed: reset reference so the centroid doesn't jump,
     *  keeping travel-so-far for slop/swipe detection. */
    private void rebase(MotionEvent e, int skip) {
        float[] c = centroid(e, skip, -1);
        boolean fresh = e.getActionMasked() == MotionEvent.ACTION_DOWN;
        float tx = fresh ? 0 : lastX - startX;
        float ty = fresh ? 0 : lastY - startY;
        lastX = c[0]; lastY = c[1];
        startX = c[0] - tx; startY = c[1] - ty;
        lastT = e.getEventTime();
    }

    private void sample(float[] c, float span, long t) {
        float dx = c[0] - lastX, dy = c[1] - lastY;   // dp
        float dt = Math.max(1, t - lastT);
        lastX = c[0]; lastY = c[1]; lastT = t;
        float dist = (float) Math.hypot(c[0] - startX, c[1] - startY);
        if (dist > MOVE_SLOP_DP) moved = true;
        if (dist > TAP_SLOP_DP) tapValid = false;

        if (edgeMode && maxFingers == 1) {
            // Edge strips: right = vertical, bottom = horizontal (v3.4).
            // 1-finger drag scrolls (touchscreen direction via addScroll;
            // horizontal uses AC Pan / Shift+Wheel per panMode in flush),
            // same velocity/momentum/haptic detents as two-finger scroll.
            if (moved) {
                if (edgeAxis == 2) {
                    velX = EMA_ALPHA * (dx / dt) + (1 - EMA_ALPHA) * velX;
                    velY = 0;
                    addScroll(dx, 0);
                } else {
                    velY = EMA_ALPHA * (dy / dt) + (1 - EMA_ALPHA) * velY;
                    velX = 0;
                    addScroll(0, dy);
                }
                scrollT = t;
                ensureFrameLoop();
            }
        } else if (maxFingers == 1) {
            // Dead zone: ignore micro-travel until it is clearly a move or the
            // tap window has passed (slow precise starts still register).
            if (!moved && t - downTime < TAP_MS) return;
            if (secondTap && moved && !dragging) {
                dragging = true;
                setGesture(GestureTable.DRAG);
                if (haptics != null) haptics.dragStart();
                notifyState();
            }
            float mmPerDp = 25.4f / 160f;
            float dxMm = dx * mmPerDp, dyMm = dy * mmPerDp;
            float speed = (float) Math.hypot(dxMm, dyMm) / dt * 1000f;  // mm/s
            speedEma = EMA_ALPHA * speed + (1 - EMA_ALPHA) * speedEma;
            float gain = gain();
            float[] r = rotate(dxMm * COUNTS_PER_MM * gain, dyMm * COUNTS_PER_MM * gain);
            accX += r[0]; accY += r[1];
            ensureFrameLoop();
        } else if (maxFingers == 2) {
            // Mode lock per gesture: decisive span change before scroll
            // axis lock => pinch-zoom; scroll axis lock first => scroll.
            if (pinchZoomEnabled && twoFingerMode == 0 && span > 0) {
                float spanDelta = Math.abs(span - spanStart);
                float travel = (float) Math.hypot(c[0] - startX, c[1] - startY);
                if (spanDelta > 20f && spanDelta > 1.3f * travel) {
                    twoFingerMode = 2;
                    spanLast = span;
                    pinchAcc = 0;
                    setGesture(GestureTable.PINCH);
                }
            }
            if (twoFingerMode == 2) {
                if (span > 0) {
                    pinchAcc += span - spanLast;
                    spanLast = span;
                    while (pinchAcc >= PINCH_STEP_DP) {
                        pinchAcc -= PINCH_STEP_DP;
                        zoomStep(true);
                    }
                    while (pinchAcc <= -PINCH_STEP_DP) {
                        pinchAcc += PINCH_STEP_DP;
                        zoomStep(false);
                    }
                }
                scrollT = t;
                return;
            }
            if (!moved) return;   // pinch checked above; tap stays a tap
            // Axis lock: once travel is decisive, commit to V or H for the
            // whole gesture so diagonal drift can't leak into the other axis.
            scrollTravelX += Math.abs(dx);
            scrollTravelY += Math.abs(dy);
            scrollSumX += dx; scrollSumY += dy;
            if (scrollAxis == 0) {
                float ax = scrollTravelX, ay = scrollTravelY;
                if ((Math.max(ax, ay) > 6f && Math.max(ax, ay) > 1.4f * Math.min(ax, ay))
                        || Math.max(ax, ay) > 18f) {
                    scrollAxis = ay >= ax ? 1 : 2;   // dominant axis wins
                    twoFingerMode = 1;
                    setGesture(GestureTable.SCROLL);
                    // Flush the travel held while undecided, on the locked axis.
                    addScroll(scrollAxis == 2 ? scrollSumX : 0,
                              scrollAxis == 1 ? scrollSumY : 0);
                    dx = 0; dy = 0;
                }
            }
            if (scrollAxis == 1) dx = 0;
            else if (scrollAxis == 2) dy = 0;
            else { dx = 0; dy = 0; }   // undecided: hold output, keep velocity clean
            velX = EMA_ALPHA * (dx / dt) + (1 - EMA_ALPHA) * velX;
            velY = EMA_ALPHA * (dy / dt) + (1 - EMA_ALPHA) * velY;
            scrollT = t;
            if (dx != 0 || dy != 0) addScroll(dx, dy);
            ensureFrameLoop();
        }
    }

    /** Hold-and-slide: move cursor by the sliding finger only, button held. */
    private void sampleSlider(MotionEvent e) {
        int idx = e.findPointerIndex(sliderId);
        if (idx < 0) return;
        float x = e.getX(idx) / density, y = e.getY(idx) / density;
        float dx = x - sliderLastX, dy = y - sliderLastY;
        long dt = Math.max(1, e.getEventTime() - sliderLastT);
        sliderLastX = x; sliderLastY = y; sliderLastT = e.getEventTime();
        if (dx == 0 && dy == 0) return;
        float mmPerDp = 25.4f / 160f;
        float dxMm = dx * mmPerDp, dyMm = dy * mmPerDp;
        float speed = (float) Math.hypot(dxMm, dyMm) / dt * 1000f;
        speedEma = EMA_ALPHA * speed + (1 - EMA_ALPHA) * speedEma;
        float gain = gain();
        float[] r = rotate(dxMm * COUNTS_PER_MM * gain,
                           dyMm * COUNTS_PER_MM * gain);
        accX += r[0]; accY += r[1];
        ensureFrameLoop();
    }

    private void endHoldSlide() {
        flush();
        out.button(1, false);   // release-all safety: button never sticks
        holdSlide = false;
        dragging = false;
        holderId = sliderId = -1;
        setGesture(null);
        if (haptics != null) haptics.dragEnd();
        notifyState();
    }

    private void addScroll(float dxDp, float dyDp) {
        float[] r = rotate(dxDp, dyDp);
        // Touchscreen-direction scrolling (natural, default ON for both
        // host profiles): content follows the fingers.
        //   fingers down  -> dy+ -> wheel+ (scroll up, content moves down)
        //   fingers up    -> dy- -> wheel- (scroll down, content moves up)
        //   fingers right -> dx+ -> pan-   (scroll left, content moves right)
        //   fingers left  -> dx- -> pan+   (scroll right, content moves left)
        // Non-natural flips both axes. The Shift+Wheel fallback sends
        // -pan, which preserves exactly these directions (see HidOut).
        float vTicks = r[1] / SCROLL_STEP_DP * scrollSpeed;
        float hTicks = r[0] / SCROLL_STEP_DP * scrollSpeed;
        accWheel += naturalScroll ? vTicks : -vTicks;
        accPan   += naturalScroll ? -hTicks : hTicks;
    }

    private void finish(View v, long t) {
        long held = t - downTime;
        if (holdSlide || holdSlideEnded) {
            if (holdSlide) endHoldSlide();
            holdSlideEnded = false;
            flush();
            return;
        }
        if (edgeMode) {
            edgeMode = false; edgeAxis = 0;
            setGesture(null);
            if (momentumEnabled && moved && t - scrollT < 80
                    && Math.hypot(velX, velY) > FLING_MIN_DP_MS) {
                flinging = true; frameT = 0; ensureFrameLoop();
            }
            flush();
            return;
        }
        if (twoFingerMode == 2) { twoFingerMode = 0; setGesture(null); flush(); return; }
        twoFingerMode = 0;
        if (secondTap) {
            secondTap = false;
            boolean wasDragging = dragging;
            dragging = false;
            flush();
            if (wasDragging && dragLock && moved) {
                // Grace window: button stays down; re-touch continues the drag.
                dragLockHolding = true;
                // Windows drag-lock latch: longer grace to re-grab
                // (selection / window drags); any touch, cancel or
                // disconnect still releases immediately.
                handler.postDelayed(releaseDragLock, hostWindows ? 5000 : 350);
                notifyState();
                flush();
                return;
            }
            out.button(1, false);                    // ends click 1 or the drag
            setGesture(null);
            if (wasDragging && haptics != null) haptics.dragEnd();
            if (!wasDragging && !moved && tapValid && held < TAP_MS) {
                // Double tap: second click.
                handler.postDelayed(() -> out.button(1, true), 30);
                handler.postDelayed(() -> out.button(1, false), 70);
                tick(v);
            }
            notifyState();
        } else if (maxFingers == 1) {
            if (!moved && tapValid && held < TAP_MS && !stoppedFling) {
                flush();
                out.button(1, true);                 // press now, release after window
                if (doubleTapDrag) {
                    pendingUp = true;
                    handler.postDelayed(releaseTap, DOUBLE_TAP_WINDOW_MS);
                } else {
                    handler.postDelayed(() -> out.button(1, false), 45);
                }
                tick(v);
                notifyState();
            }
        } else if (maxFingers == 2) {
            if (!moved && tapValid && held < MULTI_TAP_MS) {
                flush();
                out.button(2, true);
                handler.postDelayed(() -> out.button(2, false), 40);
                setGesture(GestureTable.RIGHT);
                handler.postDelayed(() -> setGesture(null), 600);
                if (haptics != null) haptics.rightClick(v); else tick(v);
            } else if (momentumEnabled && moved && t - scrollT < 80
                    && Math.hypot(velX, velY) > FLING_MIN_DP_MS) {
                flinging = true;
                frameT = 0;
                ensureFrameLoop();
            }
        } else if (maxFingers >= 3) {
            float dx = lastX - startX, dy = lastY - startY;
            if (Math.hypot(dx, dy) >= SWIPE_DP) {
                setGesture(GestureTable.THREE_SWIPE);
                handler.postDelayed(() -> setGesture(null), 600);
                threeSwipe(rotate(dx, dy)); tick(v);
            } else if (!moved && held < MULTI_TAP_MS) {
                setGesture(GestureTable.THREE_TAP);
                handler.postDelayed(() -> setGesture(null), 600);
                out.consumer(0x00CD); tick(v);
            }
        }
        flush();
    }

    private void zoomStep(boolean zoomIn) {
        // Android + Windows: Ctrl+wheel. iOS: Cmd+= / Cmd+- (some apps only).
        if (hostAndroid || hostWindows) out.ctrlWheel(zoomIn ? 1 : -1);
        else out.zoomIos(zoomIn);
        if (haptics != null) haptics.scrollTicks(1);
    }

    /** HID has no three-finger gesture; map to host shortcuts. */
    private void threeSwipe(float[] d) {
        if (hostWindows) {
            if (Math.abs(d[1]) > Math.abs(d[0])) {
                if (d[1] < 0) out.chord(0x08, 0x2B);         // up: Win+Tab Task View
                else out.chord(0x08, 0x07);                  // down: Win+D desktop
            } else if (threeFingerNav) {
                out.navButtonFor(d[0] < 0, Prefs.HOST_WINDOWS);
            } else {
                out.altTabTap(d[0] > 0);                     // walk the switcher
            }
            return;
        }
        int appMod = hostAndroid ? 0x04 : 0x08;              // Alt vs Cmd
        if (Math.abs(d[1]) > Math.abs(d[0])) {
            if (d[1] < 0) {                                  // up: Home
                if (hostAndroid) out.consumer(0x0223);       // AC Home (native)
                else out.chord(0x08, 0x0B);                  // Cmd+H (iOS)
            } else out.chord(hostAndroid ? 0x04 : 0x08,
                           hostAndroid ? 0x2B : 0x2C);       // down: Alt+Tab / Cmd+Space
        } else if (threeFingerNav) {
            // Touchscreen direction: swipe right brings the previous page
            // (Back), swipe left brings the next (Forward).
            out.navButton(d[0] < 0, hostAndroid);
        } else {
            out.chord(d[0] < 0 ? appMod : appMod | 0x02, 0x2B); // (+Shift)+Tab
        }
    }

    // ---- frame-coalesced output ----
    private void ensureFrameLoop() {
        if (!framePosted) {
            framePosted = true;
            Choreographer.getInstance().postFrameCallback(this);
        }
    }

    @Override public void doFrame(long nanos) {
        framePosted = false;
        if (flinging) {
            long now = nanos / 1_000_000;
            float dt = frameT == 0 ? 16 : Math.min(50, now - frameT);
            frameT = now;
            addScroll(velX * dt, velY * dt);
            float decay = (float) Math.pow(SCROLL_FRICTION, dt / 16f);
            velX *= decay; velY *= decay;
            if (Math.hypot(velX, velY) < FLING_STOP_DP_MS) stopFling();
        }
        flush();
        if (touching || flinging || Math.abs(accX) >= 1 || Math.abs(accY) >= 1
                || Math.abs(accWheel) >= 1 || Math.abs(accPan) >= 1) {
            ensureFrameLoop();
        }
    }

    /** Send accumulated counts, clamping to +-127 and carrying the rest. */
    private void flush() {
        int ix = clampCarry(accX), iy = clampCarry(accY);
        int iw = clampCarry(accWheel), ip = clampCarry(accPan);
        accX -= ix; accY -= iy; accWheel -= iw; accPan -= ip;
        if (ip == 0) {
            if (ix != 0 || iy != 0 || iw != 0) out.move(ix, iy, iw, 0);
        } else if (panMode == Prefs.PAN_AC) {
            out.move(ix, iy, iw, ip);
        } else if (panMode == Prefs.PAN_BOTH) {
            // Both transports: hosts honouring both will scroll twice —
            // only choose this if a host needs the combination.
            out.move(ix, iy, iw, ip);
            out.shiftWheel(0, 0, -ip);
        } else {   // PAN_SHIFT: AC Pan ignored by host, Shift+Wheel instead
            if (iw != 0) out.move(ix, iy, iw, 0);
            out.shiftWheel(iw != 0 ? 0 : ix, iw != 0 ? 0 : iy, -ip);
        }
        if ((iw != 0 || ip != 0) && haptics != null)
            haptics.scrollTicks(Math.abs(iw) + Math.abs(ip));
    }

    private static int clampCarry(float v) {
        int i = (int) v;   // trunc toward zero keeps the residual's sign
        return Math.max(-127, Math.min(127, i));
    }

    public void stopFling() {
        flinging = false;
        velX = velY = 0;
    }

    private void tick(View v) {
        if (haptics != null) haptics.click(v);
        else v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
    }
}
