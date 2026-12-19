package com.rdapps.gamepad.ds4;

import java.util.Arrays;
import java.util.zip.CRC32;
import org.junit.Test;
import static org.junit.Assert.*;

public class Ds4ReportTest {
    @Test public void packetFixtures() {
        byte[] minimal={1,0,127,(byte)255,64,0x38,1,1,50,100};
        Ds4Report r=Ds4Report.parse(minimal,minimal.length);
        assertNotNull(r);
        assertEquals(0x1013,r.buttons);
        assertEquals(8,r.hat);
        assertEquals(0,r.lx);
        assertEquals(127,r.ly);
        assertEquals(255,r.rx);
        assertEquals(64,r.ry);
        assertEquals(50,r.l2);
        assertEquals(100,r.r2);
        byte[] extended=new byte[79]; extended[0]=(byte)0xA1;extended[1]=0x11;
        System.arraycopy(minimal,1,extended,4,9);
        r=Ds4Report.parse(extended,79);
        assertNotNull(r);
        assertEquals(0x1013,r.buttons);
        assertNull(Ds4Report.parse(extended,78));
        assertNull(Ds4Report.parse(minimal,9));
        assertNull(Ds4Report.parse(new byte[]{2,0},2));
        assertEquals(-100,Ds4Report.axis(0));
        assertEquals(0,Ds4Report.axis(128));
        assertEquals(100,Ds4Report.axis(255));
        assertEquals(0,Ds4Report.neutral().buttons);
        assertEquals(8,Ds4Report.neutral().hat);
    }

    @Test public void feedbackFixtures() {
        byte[] setup=Ds4Report.output(2,0,0,0,64,0);
        assertEquals(79,setup.length);
        assertArrayEquals(new byte[]{(byte)0xbb,(byte)0xe6,(byte)0xd4,(byte)0x69},
                Arrays.copyOfRange(setup,75,79));
        byte[] combined=Ds4Report.output(7,200,0,64,0,0);
        assertEquals(7,combined[4]);
        assertEquals(200,combined[7]&255);
        assertEquals(0,combined[8]);
        assertEquals(64,combined[9]);
        CRC32 crc=new CRC32();crc.update(combined,0,75);
        for(int i=0;i<4;i++)assertEquals((crc.getValue()>>>(8*i))&255,combined[75+i]&255);
    }
}
