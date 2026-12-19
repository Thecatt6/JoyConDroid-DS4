package com.rdapps.gamepad.ds4;

import java.util.zip.CRC32;

/** Bluetooth DS4 input snapshot, using nominal (uncalibrated) IMU scales. */
public final class Ds4Report {
    public final int buttons, hat, lx, ly, rx, ry, l2, r2, battery;
    public final boolean charging;
    public final float[] gyro, accel;

    private Ds4Report(int buttons, int hat, int lx, int ly, int rx, int ry,
                      int l2, int r2, int battery, boolean charging,
                      float[] gyro, float[] accel) {
        this.buttons=buttons; this.hat=hat; this.lx=lx; this.ly=ly;
        this.rx=rx; this.ry=ry; this.l2=l2; this.r2=r2;
        this.battery=battery; this.charging=charging; this.gyro=gyro; this.accel=accel;
    }

    public static Ds4Report neutral() {
        return new Ds4Report(0,8,128,128,128,128,0,0,-1,false,null,null);
    }

    /** Android HID Host already decoded the controller; no raw Bluetooth packet. */
    static Ds4Report fromNative(int buttons, int hat, int lx, int ly, int rx, int ry,
                                int l2, int r2) {
        return new Ds4Report(buttons, hat, lx, ly, rx, ry, l2, r2, -1, false, null, null);
    }

    public Ds4Report withPeripheralData(int battery, boolean charging, float[] gyro, float[] accel) {
        return new Ds4Report(buttons, hat, lx, ly, rx, ry, l2, r2, battery, charging,
                gyro == null ? null : gyro.clone(), accel == null ? null : accel.clone());
    }

    public boolean pressed(int bit) { return (buttons & (1 << bit)) != 0; }
    private static int u(byte[] p,int i) { return p[i] & 255; }
    private static short s(byte[] p,int i) { return (short)(u(p,i)|(u(p,i+1)<<8)); }
    public static Ds4Report parse(byte[] p,int n) {
        if(p==null || n<1 || n>p.length) return null;
        int off=u(p,0)==0xA1?1:0;
        if(n<=off) return null;
        int id=u(p,off), a=id==1?off+1:id==0x11?off+3:-1;
        if(a<0 || n<a+9 || (id==0x11 && n!=off+78)) return null;
        int b=u(p,a+4),buttons=(b>>>4)|(u(p,a+5)<<4)|((u(p,a+6)&3)<<12);
        float[] gyro=null,accel=null;
        int battery=-1;
        boolean charging=false;
        if(id==0x11 && n>=a+30) {
            gyro=new float[3]; accel=new float[3];
            for(int i=0;i<3;i++) {
                gyro[i]=(float)(s(p,a+12+2*i)*Math.PI/(180*16));
                accel[i]=s(p,a+18+2*i)*9.80665f/8192f;
            }
            int status=u(p,a+29);
            battery=Math.min(10,status&15)*10;
            charging=(status&16)!=0;
        }
        return new Ds4Report(buttons,Math.min(b&15,8),u(p,a),u(p,a+1),u(p,a+2),
                u(p,a+3),u(p,a+7),u(p,a+8),battery,charging,gyro,accel);
    }

    public static int axis(int raw) {
        if(Math.abs(raw-128)<=4) return 0;
        return Math.max(-100,Math.min(100,Math.round((raw-128)*100f/(raw<128?128:127))));
    }

    public static byte[] output(int flags,int weak,int strong,int red,int green,int blue) {
        byte[] p=new byte[79];
        p[0]=(byte)0xA2;p[1]=0x11;p[2]=(byte)0xC4;p[4]=(byte)flags;
        p[7]=(byte)weak;p[8]=(byte)strong;p[9]=(byte)red;p[10]=(byte)green;p[11]=(byte)blue;
        CRC32 crc=new CRC32();crc.update(p,0,75);long v=crc.getValue();
        for(int i=0;i<4;i++) p[75+i]=(byte)(v>>>(8*i));
        return p;
    }
}
