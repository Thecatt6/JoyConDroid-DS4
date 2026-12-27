package com.rdapps.gamepad.ds4;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import java.util.function.Consumer;

/** Foreground Android HID Host bridge, tested architecture in HID Probe v3 + patch v4. */
public final class NativeDs4Input
        implements InputManager.InputDeviceListener, Ds4Feedback, AutoCloseable {
    private final InputManager manager;
    private final Consumer<Ds4Report> sink;
    private final NativeDs4State state=new NativeDs4State();
    private int source=-1;
    private boolean active;
    private boolean focused;
    private final NativeDs4Peripherals peripherals;
    private final NativeDs4Reconnect reconnect;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean capture() { return active && focused; }
    private void publish() { if (capture()) sink.accept(peripherals.decorate(state.snapshot())); }
    private void refreshPeripherals() {
        peripherals.attach(capture() && source!=-1 ? manager.getInputDevice(source) : null);
        reconnect.missing(capture() && source==-1);
    }
    @Override public void calibrateGyro(Consumer<String> result) {
        if(capture())peripherals.calibrate(result);else result.accept("Controller capture inactive");
    }
    @Override public void rumble(int left,int right) { if(capture()) peripherals.rumble(left,right); }
    @Override public void color(int rgb) { if(capture()) peripherals.color(rgb); }
    public boolean hasSource() { select(); return source!=-1; }
    public void retryConnection() { reconnect.manualRetry(); }
    public boolean touch(MotionEvent e) {
        if(!capture()) return false;
        InputDevice d=e.getDevice();
        return d!=null && !d.isVirtual() && (d.getId()==source
                || (source!=-1 && d.getVendorId()==0x054c && d.getName().contains("Wireless Controller")));
    }
    private static final String TAG = "JCD-NativeDs4";
    private long events, lastMotionLog;
    private long lastRejectedLog;

    private String describe(InputDevice d) {
        return d == null ? "missing" : d.getName()+" id="+d.getId()
                +" vid="+Integer.toHexString(d.getVendorId())
                +" pid="+Integer.toHexString(d.getProductId())
                +" sources=0x"+Integer.toHexString(d.getSources())
                +" eligible="+eligible(d);
    }

    private boolean accepts(int id, int sources, String kind) {
        select();
        if (capture() && id == source && source != -1) return true;
        InputDevice candidate = manager.getInputDevice(id);
        long now = SystemClock.elapsedRealtime();
        if (eligible(candidate) && (lastRejectedLog == 0 || now-lastRejectedLog >= 5000)) {
            lastRejectedLog = now;
            Log.i(TAG, "DROP "+kind+" active="+active+" selected="+source
                    +" eventSource=0x"+Integer.toHexString(sources)+" "+describe(candidate));
        }
        return false;
    }

    public void diagnose(String reason) {
        select();
        Log.i(TAG, reason+" active="+active+" selected="+source+" events="+events);
        for (int id:manager.getInputDeviceIds()) {
            InputDevice device=manager.getInputDevice(id);
            if (eligible(device)) Log.i(TAG, "Candidate: "+describe(device));
        }
    }

    public void focusChanged(boolean focused) {
        Log.i(TAG, "Window focus="+focused+" active="+active);
        this.focused=focused;
        if (!focused) reset();
        else diagnose("Focus gained");
        refreshPeripherals();
    }

    public NativeDs4Input(Context context, String address, Consumer<Ds4Report> sink) {
        manager=context.getSystemService(InputManager.class);
        this.sink=sink;
        peripherals=new NativeDs4Peripherals(handler,this::publish);
        reconnect=new NativeDs4Reconnect(context,handler,address);
        manager.registerInputDeviceListener(this,new Handler(Looper.getMainLooper()));
        select();
    }

    private static boolean eligible(InputDevice device) {
        if (device==null || device.isVirtual()) return false;
        int sources=device.getSources();
        boolean gamepad=(sources&InputDevice.SOURCE_GAMEPAD)==InputDevice.SOURCE_GAMEPAD
                || (sources&InputDevice.SOURCE_JOYSTICK)==InputDevice.SOURCE_JOYSTICK;
        return gamepad && (device.getVendorId()==0x054c || device.getName().equalsIgnoreCase("Wireless Controller")
                || device.getName().equalsIgnoreCase("Wireless Controller Touchpad"));
    }

    /** Returns the ID of the connected DS4's gamepad device, or -1. */
    static int find(InputManager manager) {
        int found = -1;
        int best = -1;
        for (int id : manager.getInputDeviceIds()) {
            InputDevice device = manager.getInputDevice(id);
            if (!eligible(device)) {
                continue;
            }
            int score = (device.getName().equalsIgnoreCase("Wireless Controller") ? 4 : 0)
                    + ((device.getSources() & InputDevice.SOURCE_JOYSTICK)
                            == InputDevice.SOURCE_JOYSTICK ? 2 : 0);
            if (score > best) {
                best = score;
                found = id;
            }
        }
        return found;
    }

    private void select() {
        if (source!=-1 && eligible(manager.getInputDevice(source))) return;
        source=find(manager);
        if (source!=-1) Log.i(TAG,"Input selected: "+describe(manager.getInputDevice(source)));
        refreshPeripherals();
    }

    public void setActive(boolean enabled) { active=enabled; reset(); diagnose("Capture changed"); refreshPeripherals(); }
    public void reset() { state.reset(); sink.accept(state.snapshot()); }

    public boolean key(KeyEvent event) {
        if (!accepts(event.getDeviceId(), event.getSource(), "KEY")) return false;
        int action=event.getAction();
        if (action==KeyEvent.ACTION_DOWN || action==KeyEvent.ACTION_UP) {
            boolean mapped=state.key(event.getKeyCode(),action==KeyEvent.ACTION_DOWN);
            if (event.getRepeatCount()==0) Log.i(TAG,"KEY events="+(++events)
                    +" "+KeyEvent.keyCodeToString(event.getKeyCode())+" action="+action+" mapped="+mapped);
            if (mapped) publish();
        }
        return true; // do not also navigate the phone's foreground UI
    }

    private static boolean has(MotionEvent e,int axis) {
        return e.getDevice()!=null && e.getDevice().getMotionRange(axis,e.getSource())!=null;
    }

    private static float axis(MotionEvent e,int axis) { return has(e,axis)?e.getAxisValue(axis):0f; }

    public boolean motion(MotionEvent event) {
        if (!accepts(event.getDeviceId(), event.getSource(), "MOTION")) return false;
        if ((event.getSource()&InputDevice.SOURCE_JOYSTICK)==InputDevice.SOURCE_JOYSTICK
                && event.getAction()==MotionEvent.ACTION_MOVE) {
            state.motion(axis(event,MotionEvent.AXIS_X),axis(event,MotionEvent.AXIS_Y),
                    axis(event,has(event,MotionEvent.AXIS_Z)?MotionEvent.AXIS_Z:MotionEvent.AXIS_RX),
                    axis(event,has(event,MotionEvent.AXIS_RZ)?MotionEvent.AXIS_RZ:MotionEvent.AXIS_RY),
                    axis(event,MotionEvent.AXIS_HAT_X),axis(event,MotionEvent.AXIS_HAT_Y),
                    Math.max(axis(event,MotionEvent.AXIS_LTRIGGER),axis(event,MotionEvent.AXIS_BRAKE)),
                    Math.max(axis(event,MotionEvent.AXIS_RTRIGGER),axis(event,MotionEvent.AXIS_GAS)));
            Ds4Report snapshot=state.snapshot();
            events++;
            long now=SystemClock.elapsedRealtime();
            if (lastMotionLog==0 || now-lastMotionLog>=2000) {
                lastMotionLog=now;
                Log.i(TAG,"MOTION events="+events+" id="+source+" sticks="+snapshot.lx+","+snapshot.ly
                        +","+snapshot.rx+","+snapshot.ry+" hat="+snapshot.hat
                        +" triggers="+snapshot.l2+","+snapshot.r2);
            }
            publish();
        }
        return true;
    }

    @Override public void onInputDeviceAdded(int id) { select(); }
    @Override public void onInputDeviceRemoved(int id) { if (id==source) { source=-1; peripherals.close(); reset(); select(); } }
    @Override public void onInputDeviceChanged(int id) { if (id==source && !eligible(manager.getInputDevice(id))) onInputDeviceRemoved(id); else select(); }
    @Override public void close() { active=false; reconnect.close(); peripherals.close(); reset(); manager.unregisterInputDeviceListener(this); }
}
