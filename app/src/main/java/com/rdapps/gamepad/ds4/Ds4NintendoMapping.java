package com.rdapps.gamepad.ds4;

import com.rdapps.gamepad.button.AxisEnum;
import com.rdapps.gamepad.button.ButtonEnum;
import com.rdapps.gamepad.button.ButtonState;
import com.rdapps.gamepad.protocol.ControllerType;

/** Converts the physical DS4 layout into the existing Nintendo report state. */
public final class Ds4NintendoMapping {
    private Ds4NintendoMapping() {}
    public static ButtonState map(ControllerType controllerType, Ds4Report report, boolean swap) {
        ButtonState next = new ButtonState(controllerType);
        ButtonEnum[] keys = {
                swap ? ButtonEnum.X : ButtonEnum.Y,
                swap ? ButtonEnum.A : ButtonEnum.B,
                swap ? ButtonEnum.B : ButtonEnum.A,
                swap ? ButtonEnum.Y : ButtonEnum.X,
                ButtonEnum.L, ButtonEnum.R, ButtonEnum.ZL, ButtonEnum.ZR,
                ButtonEnum.MINUS, ButtonEnum.PLUS, ButtonEnum.LEFT_STICK_BUTTON,
                ButtonEnum.RIGHT_STICK_BUTTON, ButtonEnum.HOME, ButtonEnum.CAPTURE
        };
        for (int i = 0; i < keys.length; i++) next.setButton(keys[i], report.pressed(i) ? 100 : 0);
        next.setButton(ButtonEnum.UP, report.hat == 0 || report.hat == 1 || report.hat == 7 ? 100 : 0);
        next.setButton(ButtonEnum.RIGHT, report.hat >= 1 && report.hat <= 3 ? 100 : 0);
        next.setButton(ButtonEnum.DOWN, report.hat >= 3 && report.hat <= 5 ? 100 : 0);
        next.setButton(ButtonEnum.LEFT, report.hat >= 5 && report.hat <= 7 ? 100 : 0);
        if (report.l2 > 32) next.setButton(ButtonEnum.ZL, 100);
        if (report.r2 > 32) next.setButton(ButtonEnum.ZR, 100);
        next.setAxis(AxisEnum.LEFT_STICK_X, Ds4Report.axis(report.lx));
        next.setAxis(AxisEnum.LEFT_STICK_Y, -Ds4Report.axis(report.ly));
        next.setAxis(AxisEnum.RIGHT_STICK_X, Ds4Report.axis(report.rx));
        next.setAxis(AxisEnum.RIGHT_STICK_Y, -Ds4Report.axis(report.ry));
        return next;
    }
}
