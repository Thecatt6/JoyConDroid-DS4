package com.rdapps.gamepad.ds4;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import java.util.function.Consumer;

/**
 * DS4 input that needs neither a focused window nor the screen. Buttons and sticks come from
 * {@link Ds4RootReader}; vibration, light, battery and motion still use Android's InputDevice,
 * which works from a foreground service. Main thread only.
 */
public final class Ds4BackgroundInput
        implements InputManager.InputDeviceListener, Ds4Feedback, AutoCloseable {
    private static final String TAG = "JCD-NativeDs4";
    private static final long START_TIMEOUT_MS = 30_000;
    private static final long RESTART_DELAY_MS = 1000;
    // A reader that ends sooner than this would only fail again.
    private static final long STABLE_MS = 10_000;

    /** What the root reader is doing; FAILED is final. */
    public enum State {
        STARTING, WAITING, CAPTURING, BUSY, FAILED
    }

    /** Called on the main thread. */
    public interface Listener {
        void onReport(Ds4Report report);

        void onStateChanged();
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final InputManager manager;
    private final NativeDs4Peripherals peripherals;
    private final Listener listener;
    private final String apk;
    private final String address;
    private final Runnable startTimeout = () -> fail("the root reader did not start");

    private Ds4RootClient client;
    private State state = State.STARTING;
    private String error;
    private Ds4Report last = Ds4Report.neutral();
    private volatile Ds4Report pendingReport;
    private volatile boolean reportQueued;
    private Integer color;
    private long startedAt;
    private boolean closed;

    /** Prepares background input for the DS4 with this Bluetooth address. */
    public Ds4BackgroundInput(Context context, String address, Listener listener) {
        this.apk = context.getPackageCodePath();
        this.address = address;
        this.listener = listener;
        manager = context.getSystemService(InputManager.class);
        peripherals = new NativeDs4Peripherals(handler, this::publish);
    }

    /** The peripheral APIs and the way the reader takes the DS4 both need Android 12. */
    public static boolean isSupported() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S;
    }

    /** Starts reading; the listener is told when that works or fails. */
    public void start() {
        manager.registerInputDeviceListener(this, handler);
        startReader();
    }

    public String getAddress() {
        return address;
    }

    public State getState() {
        return state;
    }

    /** True once the reader answers. Until then the focused window still has to read the DS4. */
    public boolean isRunning() {
        return state != State.STARTING && state != State.FAILED;
    }

    /** The reason after {@link State#FAILED}, or null if root was refused. */
    public String getError() {
        return error;
    }

    private void startReader() {
        startedAt = SystemClock.elapsedRealtime();
        handler.postDelayed(startTimeout, START_TIMEOUT_MS);
        Ds4RootClient next;
        try {
            next = new Ds4RootClient(new ReaderListener(), Ds4RootClient.command(apk, address));
        } catch (RuntimeException e) {
            // An unexpected address or APK path must fail the mode, not the app.
            fail("unexpected controller address or app path");
            return;
        }
        client = next;
        next.start();
    }

    /** Brings one reader's calls to the main thread and drops those of a replaced reader. */
    private final class ReaderListener implements Ds4RootClient.Listener {
        private void post(Runnable action) {
            handler.post(() -> {
                if (!closed && state != State.FAILED) {
                    action.run();
                }
            });
        }

        @Override
        public void onStatus(byte status) {
            post(() -> onReaderStatus(status));
        }

        @Override
        public void onReport(Ds4Report report) {
            // Reports are absolute state, so only the newest one matters. One
            // queued runnable at a time: a backlog behind a busy main thread
            // would otherwise replay stale stick positions with growing delay.
            pendingReport = report;
            if (!reportQueued) {
                reportQueued = true;
                handler.post(() -> {
                    reportQueued = false;
                    Ds4Report latest = pendingReport;
                    if (latest != null && !closed && state == State.CAPTURING) {
                        last = latest;
                        publish();
                    }
                });
            }
        }

        @Override
        public void onEnd(String reason) {
            post(() -> onReaderEnd(reason));
        }
    }

    private void onReaderStatus(byte status) {
        handler.removeCallbacks(startTimeout);
        if (status == Ds4RootProtocol.GRAB_FAILED) {
            fail("could not take the DS4 exclusively (EVIOCGRAB denied), see logcat JCD-NativeDs4");
            return;
        }
        if (status == Ds4RootProtocol.CAPTURING) {
            setState(State.CAPTURING);
        } else {
            setState(status == Ds4RootProtocol.BUSY ? State.BUSY : State.WAITING);
        }
    }

    private void onReaderEnd(String reason) {
        handler.removeCallbacks(startTimeout);
        long lived = SystemClock.elapsedRealtime() - startedAt;
        Log.w(TAG, "Root reader ended after " + lived + " ms: " + reason);
        if (reason != null || lived < STABLE_MS) {
            fail(reason == null ? "the root reader stopped" : reason);
            return;
        }
        setState(State.STARTING);
        handler.postDelayed(this::restart, RESTART_DELAY_MS);
    }

    private void restart() {
        if (!closed && state == State.STARTING) {
            startReader();
        }
    }

    private void fail(String reason) {
        handler.removeCallbacks(startTimeout);
        Log.w(TAG, "Background input failed: " + reason);
        error = Ds4RootClient.NO_ROOT.equals(reason) ? null : reason;
        if (client != null) {
            client.close();
        }
        setState(State.FAILED);
    }

    private void setState(State next) {
        if (state == next) {
            return;
        }
        Log.i(TAG, "Background input " + state + " -> " + next);
        state = next;
        if (next != State.CAPTURING) {
            // Nothing may stay pressed on the receiver when the DS4 is gone.
            last = Ds4Report.neutral();
            listener.onReport(last);
        }
        attachPeripherals();
        listener.onStateChanged();
    }

    private void attachPeripherals() {
        int id = state == State.CAPTURING ? NativeDs4Input.find(manager) : -1;
        peripherals.attach(id == -1 ? null : manager.getInputDevice(id));
        if (id != -1 && color != null) {
            peripherals.color(color);
        }
    }

    private void publish() {
        if (!closed && state == State.CAPTURING) {
            listener.onReport(peripherals.decorate(last));
        }
    }

    @Override
    public void rumble(int left, int right) {
        peripherals.rumble(left, right);
    }

    @Override
    public void color(int rgb) {
        color = rgb;
        peripherals.color(rgb);
    }

    @Override
    public void calibrateGyro(Consumer<String> result) {
        peripherals.calibrate(result);
    }

    @Override
    public void onInputDeviceAdded(int id) {
        attachPeripherals();
    }

    @Override
    public void onInputDeviceRemoved(int id) {
        attachPeripherals();
    }

    @Override
    public void onInputDeviceChanged(int id) {
        attachPeripherals();
    }

    /** Gives the DS4 back to Android. */
    @Override
    public void close() {
        closed = true;
        handler.removeCallbacksAndMessages(null);
        manager.unregisterInputDeviceListener(this);
        if (client != null) {
            client.close();
        }
        peripherals.close();
    }
}
