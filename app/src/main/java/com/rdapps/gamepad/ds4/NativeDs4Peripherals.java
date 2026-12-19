package com.rdapps.gamepad.ds4;

import android.hardware.BatteryState;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.hardware.lights.Light;
import android.hardware.lights.LightState;
import android.hardware.lights.LightsManager;
import android.hardware.lights.LightsRequest;
import android.os.Build;
import android.os.CombinedVibration;
import android.os.Handler;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.VibratorManager;
import android.util.Log;
import android.view.InputDevice;
import java.util.Arrays;

/** API 31+ input-device peripherals; never use the phone's own sensors/vibrator/lights. Main thread only. */
final class NativeDs4Peripherals implements SensorEventListener, AutoCloseable {
    private static final String TAG="JCD-DS4-IO";
    private final Handler handler;
    private final Runnable changed;
    private InputDevice device;
    private SensorManager sensors;
    private VibratorManager motors;
    private LightsManager lights;
    private LightsManager.LightsSession lightSession;
    private float[] gyro, accel;
    private float[] gyroBias=new float[3];
    private GyroBiasCalibration calibration;
    private java.util.function.Consumer<String> calibrationResult;
    private final Runnable finishCalibration=()->{
        if(calibration==null)return;
        float[] bias=calibration.finish();calibration=null;
        if(bias!=null)gyroBias=bias;
        java.util.function.Consumer<String> result=calibrationResult;calibrationResult=null;
        String message=bias==null?"Calibration rejected: keep the controller still and try again"
                :"Gyroscope bias calibrated for this connection";
        Log.i(TAG,message+" bias="+Arrays.toString(gyroBias));
        if(result!=null)result.accept(message);
    };
    void calibrate(java.util.function.Consumer<String> result) {
        if(device==null || gyro==null){result.accept("No controller gyroscope samples");return;}
        handler.removeCallbacks(finishCalibration);
        calibration=new GyroBiasCalibration();calibrationResult=result;
        handler.postDelayed(finishCalibration,3000);
    }
    private long gyroAt, accelAt, lastSensorUpdate, lastRumble;
    private int battery=-1, previousLeft=-1, previousRight=-1;
    private boolean charging;
    private Integer color;

    NativeDs4Peripherals(Handler handler,Runnable changed) {
        this.handler=handler; this.changed=changed;
    }

    private final Runnable poll=new Runnable() {
        public void run() {
            if(device==null) return;
            readBattery();
            handler.postDelayed(this,2000);
        }
    };

    void attach(InputDevice next) {
        if (device!=null && next!=null && device.getId()==next.getId()) return;
        close();
        if (Build.VERSION.SDK_INT<31 || next==null) return;
        device=next;
        try {
            sensors=device.getSensorManager();
            for(int type:new int[]{Sensor.TYPE_ACCELEROMETER,Sensor.TYPE_GYROSCOPE}) {
                Sensor sensor=sensors.getDefaultSensor(type);
                boolean ok=sensor!=null && sensors.registerListener(this,sensor,10000,handler);
                Log.i(TAG,"Sensor type="+type+" registered="+ok);
            }
        } catch(RuntimeException e) { Log.w(TAG,"Controller sensors unavailable",e); }
        try {
            motors=device.getVibratorManager();
            Log.i(TAG,"Controller vibrator IDs="+Arrays.toString(motors.getVibratorIds()));
        } catch(RuntimeException e) { Log.w(TAG,"Controller vibration unavailable",e); }
        try {
            lights=device.getLightsManager();
            Log.i(TAG,"Controller lights="+lights.getLights());
        } catch(RuntimeException e) { Log.w(TAG,"Controller lights unavailable",e); }
        handler.post(poll);
    }

    private void readBattery() {
        try {
            BatteryState state=device.getBatteryState();
            float capacity=state.getCapacity();
            int value=state.isPresent() && Float.isFinite(capacity) && capacity>=0 && capacity<=1
                    ? Math.round(capacity*100):-1;
            boolean charge=state.getStatus()==BatteryState.STATUS_CHARGING;
            if(value!=battery || charge!=charging) {
                battery=value; charging=charge;
                Log.i(TAG,"Battery="+battery+" charging="+charging);
                changed.run();
            }
        } catch(RuntimeException e) { Log.w(TAG,"Controller battery unavailable",e); }
    }

    Ds4Report decorate(Ds4Report report) {
        long now=SystemClock.elapsedRealtime();
        float[] corrected=null;
        if(gyro!=null && now-gyroAt<300) {
            corrected=gyro.clone();
            for(int i=0;i<3;i++) corrected[i]-=gyroBias[i];
        }
        return report.withPeripheralData(battery,charging,corrected,now-accelAt<300?accel:null);
    }

    @Override public void onSensorChanged(SensorEvent event) {
        if(device==null || event.values.length<3) return;
        long now=SystemClock.elapsedRealtime();
        if(event.sensor.getType()==Sensor.TYPE_GYROSCOPE) {
            if(gyro==null) Log.i(TAG,"First controller gyroscope sample");
            gyro=Arrays.copyOf(event.values,3); gyroAt=now;
            if(calibration!=null)calibration.add(gyro);
        } else if(event.sensor.getType()==Sensor.TYPE_ACCELEROMETER) {
            if(accel==null) Log.i(TAG,"First controller accelerometer sample");
            accel=Arrays.copyOf(event.values,3); accelAt=now;
        }
        if(now-lastSensorUpdate>=16) { lastSensorUpdate=now; changed.run(); }
    }
    @Override public void onAccuracyChanged(Sensor sensor,int accuracy) {}

    void rumble(int left,int right) {
        if(motors==null) return;
        left=Math.max(0,Math.min(255,left)); right=Math.max(0,Math.min(255,right));
        long now=SystemClock.elapsedRealtime();
        if(left==0 && right==0) {
            if(previousLeft>0 || previousRight>0) try { motors.cancel(); } catch(RuntimeException ignored) {}
            previousLeft=previousRight=0; return;
        }
        if(left==previousLeft && right==previousRight && now-lastRumble<80) return;
        try {
            int[] ids=motors.getVibratorIds();
            if(ids.length==0) return;
            if(ids.length==1) {
                motors.vibrate(CombinedVibration.createParallel(VibrationEffect.createOneShot(180,Math.max(left,right))));
            } else {
                // Android does not guarantee physical motor ordering; this is a two-channel approximation.
                Arrays.sort(ids);
                CombinedVibration.ParallelCombination combo=CombinedVibration.startParallel();
                combo.addVibrator(ids[0],VibrationEffect.createOneShot(180,Math.max(1,left)));
                combo.addVibrator(ids[1],VibrationEffect.createOneShot(180,Math.max(1,right)));
                motors.vibrate(combo.combine());
            }
            if(left!=previousLeft || right!=previousRight) Log.i(TAG,"Rumble requested L="+left+" R="+right);
            previousLeft=left; previousRight=right; lastRumble=now;
        } catch(RuntimeException e) { Log.w(TAG,"Controller rumble rejected",e); }
    }

    void color(int rgb) {
        if(lights==null || java.util.Objects.equals(color,rgb)) return;
        try {
            LightsRequest.Builder request=new LightsRequest.Builder();
            int count=0;
            for(Light light:lights.getLights()) if(light.hasRgbControl()) {
                request.addLight(light,new LightState.Builder().setColor(rgb).build()); count++;
            }
            if(count==0) { Log.i(TAG,"No RGB light exposed by controller"); return; }
            if(lightSession==null) lightSession=lights.openSession();
            lightSession.requestLights(request.build()); color=rgb;
            Log.i(TAG,"RGB requested="+Integer.toHexString(rgb));
        } catch(RuntimeException e) { Log.w(TAG,"Controller light rejected",e); }
    }

    @Override public void close() {
        handler.removeCallbacks(poll);
        handler.removeCallbacks(finishCalibration);
        if(calibrationResult!=null)calibrationResult.accept("Calibration cancelled: controller inactive");
        calibration=null;calibrationResult=null;
        gyroBias=new float[3];
        if(sensors!=null) try { sensors.unregisterListener(this); } catch(RuntimeException ignored) {}
        if(motors!=null) try { motors.cancel(); } catch(RuntimeException ignored) {}
        if(lightSession!=null) try { lightSession.close(); } catch(RuntimeException ignored) {}
        device=null; sensors=null; motors=null; lights=null; lightSession=null;
        gyro=accel=null; gyroAt=accelAt=lastSensorUpdate=lastRumble=0;
        battery=-1; charging=false; previousLeft=previousRight=-1; color=null;
    }
}
