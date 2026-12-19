package dev.hidbridge.switchsim;

final class Packets {
    // Standard HID reports, NOT including HIDP A2 transport byte: Android adds it.
    static final int[][] COMMANDS = {
        {0x02},              // controller information
        {0x08,0x00},         // normal power mode
        {0x10,0x3d,0x60,0,0,18}, // read factory stick calibration only
        {0x30,0x01},         // player light 1
        {0x40,0x00},         // disable IMU for basic test
        {0x48,0x01},         // enable vibration (neutral rumble in every packet)
        {0x03,0x30}          // full standard reports
    };
    static byte[] command(int counter,int... sub) {
        if(sub.length<1||sub.length>38)throw new IllegalArgumentException("subcommand length");
        byte[] report=new byte[49]; report[0]=1; report[1]=(byte)(counter&15);
        for(int i=2;i<10;i+=4){report[i]=0;report[i+1]=1;report[i+2]=0x40;report[i+3]=0x40;}
        for(int i=0;i<sub.length;i++)report[10+i]=(byte)sub[i];
        return report;
    }
    static byte[] rumble(int counter,boolean on) {
        byte[] report=new byte[49]; report[0]=0x10;report[1]=(byte)(counter&15);
        for(int i=2;i<10;i+=4) {report[i]=0;report[i+1]=1;report[i+2]=0x40;report[i+3]=(byte)(on?0x60:0x40);}
        return report;
    }
    static String hex(byte[] data){StringBuilder b=new StringBuilder();for(byte v:data)b.append(String.format(java.util.Locale.ROOT,"%02X",v&255));return b.toString();}
}
