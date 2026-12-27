package com.rdapps.gamepad.protocol;

import static com.rdapps.gamepad.log.JoyConLog.log;
import static com.rdapps.gamepad.toast.ToastHelper.missingPermission;

import android.Manifest;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.os.Build;
import com.google.android.gms.common.util.Hex;
import com.rdapps.gamepad.BuildConfig;
import com.rdapps.gamepad.amiibo.AmiiboConfig;
import com.rdapps.gamepad.button.AxisEnum;
import com.rdapps.gamepad.button.ButtonEnum;
import com.rdapps.gamepad.button.ButtonState;
import com.rdapps.gamepad.command.handler.InputHandler;
import com.rdapps.gamepad.command.handler.OutputHandler;
import com.rdapps.gamepad.device.AbstractDevice;
import com.rdapps.gamepad.led.LedState;
import com.rdapps.gamepad.log.JoyConLog;
import com.rdapps.gamepad.memory.ControllerMemory;
import com.rdapps.gamepad.report.InputReport;
import com.rdapps.gamepad.report.OutputReport;
import com.rdapps.gamepad.sensor.AccelerometerEvent;
import com.rdapps.gamepad.sensor.GyroscopeEvent;
import com.rdapps.gamepad.util.BluetoothCompanion;
import com.rdapps.gamepad.util.ByteUtils;

import com.rdapps.gamepad.vibrator.RumbleData;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.Getter;
import lombok.Setter;

public class JoyController extends AbstractDevice {
    private static final String TAG = JoyController.class.getName();

    @Getter
    private final ControllerType controllerType;

    //Memory
    @Getter
    private final ControllerMemory controllerMemory;

    //Button State
    private final ButtonState buttonState;
    private volatile ButtonState ds4State;
    private volatile int ds4PacketRate=60;
    public void setDs4PacketRate(int rate) {
        ds4PacketRate=Math.max(15,Math.min(60,rate));
        android.util.Log.i("JCD-NativeDs4","Full report rate="+ds4PacketRate);
    }
    public int getDs4PacketRate() { return ds4PacketRate; }
    private volatile com.rdapps.gamepad.ds4.Ds4Report ds4Report;
    public ButtonState getButtonState() { ButtonState snapshot = ds4State; return snapshot != null ? snapshot : buttonState; }
    public com.rdapps.gamepad.ds4.Ds4Report getDs4Report() { return ds4Report; }
    public boolean isDs4Mode() { return ds4State != null; }

    public void setDs4Mode(boolean enabled) {
        ds4State = enabled ? new ButtonState(controllerType) : null;
        ds4Report = enabled ? com.rdapps.gamepad.ds4.Ds4Report.neutral() : null;
        accelerometerEvents.clear();
        gyroscopeEvents.clear();
    }

    public void applyDs4(com.rdapps.gamepad.ds4.Ds4Report report, boolean swap) {
        if (!isDs4Mode()) return;
        ButtonState next = com.rdapps.gamepad.ds4.Ds4NintendoMapping.map(controllerType, report, swap);
        com.rdapps.gamepad.ds4.Ds4Report previous=ds4Report;
        ds4Report = report;
        ds4State = next;
        if (report.battery >= 0) {
            state.setBatteryLevel(report.battery / 100f);
            state.setCharging(report.charging);
        }
        // Android host can consume the conventional HID report before the Nintendo handshake
        // or after explicit 0x3f mode. Don't poll/send it in full Nintendo mode.
        if (state.getInputReportMode()==com.rdapps.gamepad.report.InputReportMode.SIMPLE_HID
                && isConnected() && previous!=null
                && (previous.buttons!=report.buttons || previous.hat!=report.hat
                    || previous.lx!=report.lx || previous.ly!=report.ly
                    || previous.rx!=report.rx || previous.ry!=report.ry
                    || previous.l2!=report.l2 || previous.r2!=report.r2)) {
            inputHandler.sendSimpleHidReport();
        }
    }

    //Amiibo
    @Getter
    private final AmiiboConfig amiiboConfig;

    //Executor Service
    @Getter
    private final ScheduledExecutorService executorService;
    private ScheduledFuture<?> scheduledFuture;

    //Config
    private final JoyControllerConfig controllerConfig;

    //Output Handler
    @Setter
    @Getter
    private OutputHandler outputHandler;

    //Input Handler
    @Setter
    @Getter
    private InputHandler inputHandler;

    //State
    @Getter
    private final JoyControllerState state;

    @Getter
    private final Queue<AccelerometerEvent> accelerometerEvents = new LinkedBlockingQueue<>();
    @Getter
    private final Queue<GyroscopeEvent> gyroscopeEvents = new LinkedBlockingQueue<>();

    @Getter
    @Setter
    private Callback callbackFunction;

    @Getter
    @Setter
    private JoyControllerListener listener;

    private final AtomicBoolean isInFullMode;

    /*
     * Bluetooth link-mode gating: a report landing inside BTM's Sniff Mode /
     * SetTsi renegotiation window makes the Switch disconnect (confirmed via
     * host-side HCI capture, 2026-08-20). JoyConDroidCompanion's Mode-Change
     * hook can't see the renegotiation *start* (no hook on the outbound Sniff
     * Mode command), only its *result* — so whenever the observed link mode
     * changes to or from Sniff, treat the following LINK_MODE_QUIET_MS as
     * unsafe to send in, on the assumption a fresh renegotiation may still be
     * settling. The published mode carries no link handle, so changes of the
     * DS4's own link look identical to the Switch's; if transitions flap,
     * gating suspends itself for a while instead of stalling every report.
     * Falls
     * back to sending unconditionally when getBluetoothLinkMode() reports
     * LINK_MODE_UNKNOWN (module not installed, or no hook target found on
     * this device) — see WAIT_BEFORE_HANDSHAKE_MS in JoyControllerConfig for
     * that fallback path's own mitigation.
     */
    private static final long LINK_MODE_QUIET_MS = 75;
    private static final long LINK_MODE_WINDOW_MS = 1000;
    private static final int LINK_MODE_MAX_EPISODES = 4;
    private static final long LINK_MODE_SUSPEND_MS = 2000;
    private volatile BluetoothCompanion.LinkMode lastLinkMode = null;
    private volatile long linkQuietUntilNanos = 0;
    private volatile long linkGateSuspendedUntilNanos = 0;
    private int linkGateEpisodes;
    private long linkGateWindowStartNanos;

    JoyController(
            Context context,
            ControllerType controllerType,
            ControllerMemory controllerMemory,
            ButtonState buttonState,
            AmiiboConfig amiiboConfig,
            ScheduledExecutorService executorService,
            JoyControllerConfig controllerConfig,
            JoyControllerState state,
            JoyControllerListener listener) {
        super(
                context,
                controllerType.getBtName(),
                controllerType.getSubClass(),
                controllerType.getHidName(),
                controllerType.getHidDescription(),
                controllerType.getHidProvider(),
                controllerType.getDescriptor()
        );

        this.controllerType = controllerType;
        this.controllerMemory = controllerMemory;
        this.buttonState = buttonState;
        this.amiiboConfig = amiiboConfig;
        this.executorService = executorService;
        this.controllerConfig = controllerConfig;
        this.state = state;
        this.listener = listener;
        this.isInFullMode = new AtomicBoolean(false);
    }

    public void setButton(ButtonEnum button, int value) {
        this.buttonState.setButton(button, value);
    }

    public int getButton(ButtonEnum button) {
        return getButtonState().getButton(button);
    }

    public void setAxis(AxisEnum axis, int value) {
        this.buttonState.setAxis(axis, value);
    }

    public int getAxis(AxisEnum axis) {
        return getButtonState().getAxis(axis);
    }

    public void setAmiiboBytes(byte[] bytes) {
        amiiboConfig.setAmiiboBytes(bytes);
    }

    @Override
    public void setRemoteDevice(BluetoothDevice pluggedDevice) {
        super.setRemoteDevice(pluggedDevice);
        // TODO Is handshake needed?
        if (Objects.nonNull(pluggedDevice)) {
            log(TAG, "Handshake sent.");
            startHandShake();
        } else {
            log(TAG, "Reconnect.");
        }
    }

    private void startHandShake() {
        try {
            if (!executorService.isShutdown()) {
                executorService.schedule(
                        inputHandler::sendHandShake,
                        controllerConfig.getWaitBeforeHandshakeMs(),
                        TimeUnit.MILLISECONDS);
            }
        } catch (RejectedExecutionException e) {
            JoyConLog.log(TAG, "Executor Rejected", e);
        }
    }

    private volatile long fullModeGeneration;

    public synchronized void startFullReportMode() {
        stopFullReportMode();
        isInFullMode.set(true);
        final long generation=++fullModeGeneration;
        executorService.execute(() -> {
            while (isInFullMode.get() && fullModeGeneration==generation) {
                long startTime = System.nanoTime();
                boolean result = inputHandler.sendFullReport();
                if (!simulatorTrace && !isDs4Mode()) log(TAG, "Result: " + result);
                long deadline = startTime + getDelay();
                // Preserve sub-millisecond timing (16.666 ms at 60 Hz), and
                // avoid catch-up bursts if Bluetooth or Android stalls.
                while (isInFullMode.get() && fullModeGeneration == generation) {
                    long remaining = deadline - System.nanoTime();
                    if (remaining <= 0) break;
                    java.util.concurrent.locks.LockSupport.parkNanos(remaining);
                    if (Thread.currentThread().isInterrupted()) return;
                }
            }
        });
    }

    private long getDelay() {
        long delay = 1_000_000_000L / (isDs4Mode() ? ds4PacketRate : Math.max(1,controllerConfig.getPacketRate()));
        if (!simulatorTrace && !isDs4Mode()) JoyConLog.log(TAG, "Delay: " + delay);
        return delay;
    }

    public synchronized void stopFullReportMode() {
        fullModeGeneration++;
        isInFullMode.set(false);
        if (Objects.nonNull(scheduledFuture) && !scheduledFuture.isCancelled()) {
            scheduledFuture.cancel(false);
        }
    }

    public void setPlayerLights(byte lightsByte) {
        int playerLights = lightsByte & 0xFF;
        state.setPlayerLights(lightsByte);
        if (Objects.nonNull(listener)) {
            LedState[] leds = new LedState[]{
                    LedState.OFF,
                    LedState.OFF,
                    LedState.OFF,
                    LedState.OFF
            };

            int i = 0;
            while (playerLights > 0) {
                if ((playerLights & 1) == 1) {
                    leds[i % 4] = (i / 4 == 0) ? LedState.ON : LedState.BLINK;
                }
                i++;
                playerLights >>>= 1;
            }

            listener.setPlayerLights(leds[0], leds[1], leds[2], leds[3]);
        }
    }

    public void setSensorMode(JoyControllerState.SensorMode mode) {
        state.setSensorMode(mode);
        if (mode == JoyControllerState.SensorMode.QUATERNION) {
            state.getQuaternionPacker().reset();
        }
    }

    public void setVibrationEnabled(boolean enabled) {
        state.setVibrationEnabled(enabled);
        if (!enabled && listener != null) listener.rumble(0, 0);
    }

    public void rumble(RumbleData rumbleData) {
        if (!state.isVibrationEnabled() || listener == null) {
            return;
        }
        listener.rumble(rumbleData.getLeftAmplitude(), rumbleData.getRightAmplitude());
    }

    @Override
    public void onGetReport(BluetoothDevice device, byte type, byte id, int bufferSize) {
        log(TAG, "Get Report Type: " + type + " Id: " + id + " bufferSize: " + bufferSize, true);
    }

    @Override
    public void onSetReport(BluetoothDevice device, byte type, byte id, byte[] data) {
        log(TAG, "Set Report Type: " + type + " Id: " + id + " data: "
                + Hex.bytesToStringUppercase(data), true);
    }

    @Override
    public void onSetProtocol(BluetoothDevice device, byte protocol) {
        log(TAG, "Set Protocol Protocol: " + ByteUtils.encodeHexString(protocol), true);
    }

    @Override
    public void onInterruptData(BluetoothDevice device, byte reportId, byte[] data) {
        //log(TAG, "Interrupt Data Report ID: " + ByteUtils.encodeHexString(reportId) + " data: "
        //        + Hex.bytesToStringUppercase(data));
        OutputReport outputReport = new OutputReport(reportId, data);
        if (ByteUtils.asList(BuildConfig.DEBUG_OUTPUT).contains(outputReport.getReportId())) {
            log(TAG, outputReport.toString());
        }
        outputHandler.handleOutputReport(outputReport);
    }

    @Override
    public void connectingDevice(BluetoothDevice pluggingDevice) {

    }

    @Override
    public void stop() {
        stopFullReportMode();
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (!isDs4Mode() && Objects.nonNull(event) && Objects.nonNull(event.sensor)) {
            if (event.sensor.getType() == Sensor.TYPE_ACCELEROMETER && isAccelerometerEnabled()) {
                accelerometerEvents.add(AccelerometerEvent.createFromSensorEvent(event));
            } else if (event.sensor.getType() == Sensor.TYPE_GYROSCOPE && isGyroscopeEnabled()) {
                gyroscopeEvents.add(GyroscopeEvent.createFromSensorEvent(event));
            }
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int i) {

    }

    /**
     * Returns true if a report should be held back right now because the
     * observed Bluetooth link mode either just changed or changed within the
     * last {@link #LINK_MODE_QUIET_MS}. Always false when no link-mode
     * signal is available (see field comment above).
     */
    private boolean isLinkModeUnsettled() {
        BluetoothCompanion.LinkMode mode = BluetoothCompanion.getBluetoothLinkMode();
        if (mode == BluetoothCompanion.LinkMode.UNKNOWN) {
            lastLinkMode = null;
            return false;
        }
        long now = System.nanoTime();
        synchronized (this) {
            if (mode != lastLinkMode) {
                BluetoothCompanion.LinkMode previous = lastLinkMode;
                lastLinkMode = mode;
                if (previous == null
                        || (previous != BluetoothCompanion.LinkMode.SNIFF
                                && mode != BluetoothCompanion.LinkMode.SNIFF)) {
                    // First observation, or a change that cannot be a Sniff
                    // renegotiation: nothing to protect, and no quiet window.
                    return false;
                }
                if (now < linkGateSuspendedUntilNanos) {
                    return false;
                }
                if (linkGateWindowStartNanos == 0
                        || TimeUnit.NANOSECONDS.toMillis(now - linkGateWindowStartNanos)
                                > LINK_MODE_WINDOW_MS) {
                    linkGateWindowStartNanos = now;
                    linkGateEpisodes = 0;
                }
                if (++linkGateEpisodes > LINK_MODE_MAX_EPISODES) {
                    // The mode is flapping (often the DS4 link, whose changes
                    // are published through the same handle-less file). Holding
                    // every report then feels like seconds of input delay, so
                    // send again and accept the renegotiation risk for a while.
                    linkGateSuspendedUntilNanos = now
                            + TimeUnit.MILLISECONDS.toNanos(LINK_MODE_SUSPEND_MS);
                    linkQuietUntilNanos = 0;
                    log(TAG, "Link-mode gating suspended: mode is flapping");
                    return false;
                }
                linkQuietUntilNanos = now + TimeUnit.MILLISECONDS.toNanos(LINK_MODE_QUIET_MS);
                return true;
            }
            return now < linkQuietUntilNanos;
        }
    }

    private volatile boolean simulatorTrace;
    private long simulatorLastTrace;
    private byte[] simulatorLastInput;
    public void setSimulatorTrace(boolean enabled) { simulatorTrace = enabled; }

    public boolean sendReport(InputReport report) {
        if (isLinkModeUnsettled()) {
            log(TAG, "Skipping report, link mode unsettled: " + report.getReportId());
            return false;
        }
        if ((!(simulatorTrace || isDs4Mode()) || (report.getReportId() & 255) != 0x30)
                && ByteUtils.asList(BuildConfig.DEBUG_INPUT).contains(report.getReportId())) {
            log(TAG, report.toString());
        }
        BluetoothHidDevice proxy = getProxy();
        BluetoothDevice remoteDevice = getRemoteDevice();
        if (Objects.nonNull(proxy) && Objects.nonNull(remoteDevice)) {
            try {
                byte[] payload = report.build();
                boolean accepted = proxy.sendReport(remoteDevice, report.getReportId(), payload);
                if (simulatorTrace) {
                    int id = report.getReportId() & 255;
                    long now = android.os.SystemClock.elapsedRealtime();
                    byte[] input = id == 0x30 && payload.length >= 11
                            ? java.util.Arrays.copyOfRange(payload, 2, 11) : null;
                    boolean changed = input != null && !java.util.Arrays.equals(input, simulatorLastInput);
                    boolean buttonsChanged = input != null && (simulatorLastInput == null
                            || input[0]!=simulatorLastInput[0] || input[1]!=simulatorLastInput[1]
                            || input[2]!=simulatorLastInput[2]);
                    if (id == 0x21 || now - simulatorLastTrace >= 1000
                            || buttonsChanged || (changed && now - simulatorLastTrace >= 200)) {
                        if (id != 0x21) {
                            simulatorLastTrace = now;
                            simulatorLastInput = input;
                        }
                        android.util.Log.i("JCD-SwitchSim", String.format(java.util.Locale.ROOT,
                                "TX id=%02X accepted=%s data=%s", id, accepted, Hex.bytesToStringUppercase(payload)));
                    }
                }
                return accepted;
            } catch (SecurityException ex) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    missingPermission(context, Manifest.permission.BLUETOOTH_CONNECT);
                    log(TAG, "Missing permission", ex);
                }
            }
        } else {
            log(TAG, "Could not send Report: " + report.toString());
            stopFullReportMode();
        }
        return false;
    }

    public void showAmiiboPicker() {
        if (Objects.nonNull(listener)) {
            listener.showAmiiboPicker();
        }
    }

    public boolean isInFullMode() {
        return isInFullMode.get();
    }
}
