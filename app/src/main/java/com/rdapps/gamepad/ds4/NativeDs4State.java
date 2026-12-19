package com.rdapps.gamepad.ds4;

import android.view.KeyEvent;

/** State in the same logical DS4 layout as Ds4Report.parse(), independent of transport. */
final class NativeDs4State {
    private int buttons, dpad;
    private int lx=128, ly=128, rx=128, ry=128, l2, r2, hx, hy;

    private static int button(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_X: return 0; // square
            case KeyEvent.KEYCODE_BUTTON_A: return 1; // cross
            case KeyEvent.KEYCODE_BUTTON_B: return 2; // circle
            case KeyEvent.KEYCODE_BUTTON_Y: return 3; // triangle
            case KeyEvent.KEYCODE_BUTTON_L1: return 4;
            case KeyEvent.KEYCODE_BUTTON_R1: return 5;
            case KeyEvent.KEYCODE_BUTTON_L2: return 6;
            case KeyEvent.KEYCODE_BUTTON_R2: return 7;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return 8;
            case KeyEvent.KEYCODE_BUTTON_START: return 9;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return 10;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return 11;
            case KeyEvent.KEYCODE_BUTTON_MODE: return 12;
            default: return -1;
        }
    }

    boolean key(int code, boolean down) {
        int bit=button(code);
        if (bit>=0) {
            buttons=down ? buttons | (1<<bit) : buttons & ~(1<<bit);
            return true;
        }
        if (code>=KeyEvent.KEYCODE_DPAD_UP && code<=KeyEvent.KEYCODE_DPAD_RIGHT) {
            bit=code-KeyEvent.KEYCODE_DPAD_UP;
            dpad=down ? dpad | (1<<bit) : dpad & ~(1<<bit);
            return true;
        }
        return false;
    }

    private static int stick(float value) {
        if (!Float.isFinite(value)) return 128;
        return Math.round((Math.max(-1,Math.min(1,value))+1)*127.5f);
    }

    private static int trigger(float value) {
        if (!Float.isFinite(value)) return 0;
        return Math.round(Math.max(0,Math.min(1,value))*255);
    }

    private static int direction(float value) { return value>.5f ? 1 : value<-.5f ? -1 : 0; }

    void motion(float x,float y,float rightX,float rightY,float hatX,float hatY,float left,float right) {
        lx=stick(x); ly=stick(y); rx=stick(rightX); ry=stick(rightY);
        hx=direction(hatX); hy=direction(hatY); l2=trigger(left); r2=trigger(right);
    }

    private static int hat(int x,int y) {
        if (y<0) return x<0 ? 7 : x>0 ? 1 : 0;
        if (y>0) return x<0 ? 5 : x>0 ? 3 : 4;
        return x<0 ? 6 : x>0 ? 2 : 8;
    }

    Ds4Report snapshot() {
        int x=hx+((dpad&8)!=0?1:0)-((dpad&4)!=0?1:0);
        int y=hy+((dpad&2)!=0?1:0)-((dpad&1)!=0?1:0);
        return Ds4Report.fromNative(buttons,hat(x,y),lx,ly,rx,ry,l2,r2);
    }

    void reset() {
        buttons=dpad=hx=hy=l2=r2=0;
        lx=ly=rx=ry=128;
    }
}
