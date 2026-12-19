package com.rdapps.gamepad.ds4;

import android.view.KeyEvent;
import org.junit.Test;
import static org.junit.Assert.*;

public class NativeDs4StateTest {
    @Test public void keysAxesAndRelease() {
        GyroBiasCalibration c=new GyroBiasCalibration();
        for(int i=0;i<100;i++)c.add(new float[]{0.02f,-0.01f,0.03f});
        float[] bias=c.finish();assertNotNull(bias);
        assertEquals(20,Math.round(bias[0]*1000));
        c.add(new float[]{1,0,0});assertNull(c.finish());
        assertNull(new GyroBiasCalibration().finish());
        NativeDs4State state=new NativeDs4State();
        assertEquals(8,state.snapshot().hat);
        assertEquals(128,state.snapshot().lx);
        int[] keys={KeyEvent.KEYCODE_BUTTON_X,KeyEvent.KEYCODE_BUTTON_A,KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_Y,KeyEvent.KEYCODE_BUTTON_L1,KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_L2,KeyEvent.KEYCODE_BUTTON_R2,KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_BUTTON_START,KeyEvent.KEYCODE_BUTTON_THUMBL,KeyEvent.KEYCODE_BUTTON_THUMBR,
            KeyEvent.KEYCODE_BUTTON_MODE};
        for(int i=0;i<keys.length;i++) {
            state.key(keys[i],true);
            assertEquals(1<<i,state.snapshot().buttons);
            state.key(keys[i],false);
            assertEquals(0,state.snapshot().buttons);
        }
        state.key(KeyEvent.KEYCODE_DPAD_UP,true);
        state.key(KeyEvent.KEYCODE_DPAD_RIGHT,true);
        assertEquals(1,state.snapshot().hat);
        state.key(KeyEvent.KEYCODE_DPAD_UP,false);
        state.key(KeyEvent.KEYCODE_DPAD_RIGHT,false);
        state.motion(-1,1,1,-1,-1,1,0.5f,1);
        Ds4Report r=state.snapshot();
        assertEquals(0,r.lx); assertEquals(255,r.ly);
        assertEquals(255,r.rx); assertEquals(0,r.ry);
        assertEquals(5,r.hat); assertEquals(128,r.l2); assertEquals(255,r.r2);
        float[] gyro={1,2,3},accel={4,5,6};
        Ds4Report decorated=r.withPeripheralData(67,true,gyro,accel);
        gyro[0]=0; accel[0]=0;
        assertEquals(67,decorated.battery); assertEquals(1,decorated.charging?1:0);
        assertEquals(1,(long)decorated.gyro[0]); assertEquals(4,(long)decorated.accel[0]);
        assertEquals(r.hat,decorated.hat); assertEquals(r.lx,decorated.lx);
        state.reset();
        r=state.snapshot();
        assertEquals(0,r.buttons); assertEquals(8,r.hat); assertEquals(128,r.lx); assertEquals(0,r.r2);
    }
}
