package com.rdapps.gamepad.ds4;

import java.util.function.Consumer;

/** What the app can do to the connected DS4, whichever way its input is read. */
public interface Ds4Feedback {
    void rumble(int left, int right);

    void color(int rgb);

    void calibrateGyro(Consumer<String> result);
}
