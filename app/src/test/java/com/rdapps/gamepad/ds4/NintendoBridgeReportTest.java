package com.rdapps.gamepad.ds4;

import android.view.KeyEvent;
import com.rdapps.gamepad.protocol.ControllerType;
import com.rdapps.gamepad.report.InputReport;
import org.junit.Test;
import static org.junit.Assert.*;

public class NintendoBridgeReportTest {
    private static InputReport report(NativeDs4State state, boolean swap) {
        InputReport report=new InputReport(InputReport.Type.STANDARD_FULL_REPORT);
        report.fillFullButtonReport(ControllerType.PRO_CONTROLLER,
                Ds4NintendoMapping.map(ControllerType.PRO_CONTROLLER,state.snapshot(),swap));
        return report;
    }
    @Test public void nintendoWireLayout() {
        NativeDs4State state=new NativeDs4State();
        state.key(KeyEvent.KEYCODE_BUTTON_A,true); // cross, Nintendo B by position
        state.key(KeyEvent.KEYCODE_BUTTON_R1,true);
        state.key(KeyEvent.KEYCODE_DPAD_UP,true);
        state.motion(1,-1,-1,1,0,0,1,0);
        InputReport r=report(state,false);
        byte[] p=r.build();
        assertEquals(0x30,r.getReportId());
        assertEquals(48,p.length);
        assertEquals(0x44,p[2]&255); // B and R
        assertEquals(0x82,p[4]&255); // ZL and Up
        assertEquals(0xff,p[5]&255); assertEquals(0xff,p[6]&255); assertEquals(0xff,p[7]&255);
        assertEquals(0,p[8]&255); assertEquals(0,p[9]&255); assertEquals(0,p[10]&255);
        InputReport simple=new InputReport(InputReport.Type.SIMPLE_HID_REPORT);
        simple.fillShortButtonReport(ControllerType.PRO_CONTROLLER,Ds4NintendoMapping.map(ControllerType.PRO_CONTROLLER,state.snapshot(),false));
        byte[] shortData=simple.build();
        assertEquals(0x3f,simple.getReportId());
        assertEquals(0x21,shortData[0]&255); // B and R
        assertEquals(0x40,shortData[1]&255); // ZL
        assertEquals(0,shortData[2]); // D-pad up
        assertEquals(255,shortData[3]&255); assertEquals(255,shortData[4]&255);
        assertEquals(0,shortData[5]&255); assertEquals(0,shortData[6]&255);
        assertEquals(0,shortData[7]&255); assertEquals(0,shortData[8]&255);
        assertEquals(255,shortData[9]&255); assertEquals(255,shortData[10]&255);
        assertEquals(0x48,report(state,true).build()[2]&255); // swap cross to A
        state.reset();
        p=report(state,false).build();
        assertEquals(0,p[2]); assertEquals(0,p[3]); assertEquals(0,p[4]);
        assertEquals(0,p[5]&255); assertEquals(8,p[6]&255); assertEquals(128,p[7]&255);
        assertEquals(0x21,new InputReport(InputReport.Type.SUBCOMMAND_REPLY_REPORT).getReportId());
        assertEquals(48,new InputReport(InputReport.Type.SUBCOMMAND_REPLY_REPORT).build().length);
        assertEquals(11,new InputReport(InputReport.Type.SIMPLE_HID_REPORT).build().length);
    }
}
