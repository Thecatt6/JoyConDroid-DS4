package com.rdapps.gamepad.ds4;

import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Reads a DS4 straight from the kernel. {@link Ds4RootClient} starts it as root with
 * app_process, as a separate process that ends with the app.
 *
 * <p>Android gives gamepad events only to the focused window and none with the screen off, where
 * every DS4 button also wakes the phone. This takes the event nodes exclusively (EVIOCGRAB), so
 * Android sees nothing until the reader ends. Motion sensors are left to Android.
 */
public final class Ds4RootReader {
    private static final String TAG = "JCD-NativeDs4";
    private static final int EVIOCGRAB = 0x40044590;
    private static final int SONY = 0x054c;
    private static final int BTN_TOUCH = 0x14a;
    private static final int RESCAN_MS = 1000;
    // How long a new controller is only watched, see takeOver().
    private static final int SETTLE_MS = 500;
    // The touchpad node can appear shortly after the gamepad node.
    private static final int LATE_SCANS = 3;
    // The controller reports sticks far more often than the 60 Hz the receiver gets.
    private static final int STICK_INTERVAL_MS = 8;
    private static final int EVENT_SIZE = Process.is64Bit() ? 24 : 16;

    private static final class Node {
        final String name;
        final boolean gamepad;
        final boolean driver;
        final boolean exactMatch;
        FileDescriptor fd;
        boolean grabbed;

        Node(String name, boolean gamepad, boolean driver, boolean exactMatch) {
            this.name = name;
            this.gamepad = gamepad;
            this.driver = driver;
            this.exactMatch = exactMatch;
        }
    }

    private final File devices;
    private final File classes;
    private final File procDevices;
    private final String address;
    private final OutputStream out;
    private final List<Node> nodes = new ArrayList<>();
    private final ByteBuffer events =
            ByteBuffer.allocate(64 * EVENT_SIZE).order(ByteOrder.nativeOrder());

    private EvdevDs4State state;
    private String grabFailure;
    private int lateScans;
    private byte status = -1;
    private boolean pending;
    private int sentDigital;
    private long sentAt;

    Ds4RootReader(File devices, File classes, String address, OutputStream out) {
        this(devices, classes, new File("/proc/bus/input/devices"), address, out);
    }

    Ds4RootReader(File devices, File classes, File procDevices, String address,
            OutputStream out) {
        this.devices = devices;
        this.classes = classes;
        this.procDevices = procDevices;
        this.address = address;
        this.out = out;
    }

    /** Entry point for app_process. The only argument is the Bluetooth address of the DS4. */
    public static void main(String[] args) {
        try (OutputStream out = new FileOutputStream(FileDescriptor.out)) {
            new Ds4RootReader(new File("/dev/input"), new File("/sys/class/input"),
                    new File("/proc/bus/input/devices"), args[0], out)
                    .run(FileDescriptor.in);
        } catch (IOException | ErrnoException | RuntimeException e) {
            // Ending also closes the nodes, which gives the DS4 back to Android.
            Log.w(TAG, "Root reader ends", e);
        }
        System.exit(0);
    }

    /** Runs until the app closes the control stream, which also happens if the app dies. */
    void run(FileDescriptor control) throws IOException, ErrnoException {
        out.write(Ds4RootProtocol.magic());
        long nextScan = now();
        while (true) {
            if (needsScan() && now() >= nextScan) {
                scan();
                nextScan = now() + (state != null && !capturing() ? SETTLE_MS : RESCAN_MS);
            }
            StructPollfd[] polled = new StructPollfd[nodes.size() + 1];
            polled[0] = poll(control);
            for (int i = 0; i < nodes.size(); i++) {
                polled[i + 1] = poll(nodes.get(i).fd);
            }
            Os.poll(polled, timeout(nextScan));
            if (polled[0].revents != 0) {
                disconnect();
                return;
            }
            boolean lost = false;
            List<Node> open = new ArrayList<>(nodes);
            for (int i = 0; i < open.size(); i++) {
                if (polled[i + 1].revents != 0 && !read(open.get(i))) {
                    lost |= open.get(i).gamepad;
                    close(open.get(i));
                    nodes.remove(open.get(i));
                }
            }
            if (lost) {
                disconnect();
                report(Ds4RootProtocol.WAITING);
                nextScan = now() + RESCAN_MS;
            }
            flush();
        }
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    private static StructPollfd poll(FileDescriptor fd) {
        StructPollfd poll = new StructPollfd();
        poll.fd = fd;
        poll.events = (short) OsConstants.POLLIN;
        return poll;
    }

    private boolean capturing() {
        return status == Ds4RootProtocol.CAPTURING;
    }

    private boolean needsScan() {
        return !capturing() || lateScans > 0;
    }

    private int timeout(long nextScan) {
        long next = Long.MAX_VALUE;
        if (needsScan()) {
            next = nextScan;
        }
        if (pending) {
            next = Math.min(next, sentAt + STICK_INTERVAL_MS);
        }
        return next == Long.MAX_VALUE ? -1 : (int) Math.max(0, next - now());
    }

    private void scan() throws IOException {
        if (state != null && (capturing() || state.released()) && !takeOver()) {
            disconnect();
            report(Ds4RootProtocol.BUSY);
            return;
        }
        if (capturing() && --lateScans <= 0) {
            return;
        }
        List<Node> found = find();
        if (state == null && found.stream().noneMatch(node -> node.gamepad)) {
            // No reason to keep the touchpad from Android without the gamepad.
            report(Ds4RootProtocol.WAITING);
            return;
        }
        for (Node node : found) {
            if (isOpen(node) || (node.gamepad && state != null)) {
                continue;
            }
            try {
                node.fd = Os.open(new File(devices, node.name).getPath(),
                        OsConstants.O_RDONLY | OsConstants.O_NONBLOCK | OsConstants.O_CLOEXEC, 0);
            } catch (ErrnoException e) {
                continue;
            }
            nodes.add(node);
            if (node.gamepad) {
                state = new EvdevDs4State(node.driver);
            }
        }
    }

    /**
     * Takes the opened nodes from Android. A new controller is watched first and taken only with
     * no button down: Android would never see the release and would treat it as held forever.
     *
     * @return false if another program already holds the gamepad
     */
    private boolean takeOver() throws IOException {
        for (Node node : new ArrayList<>(nodes)) {
            if (node.grabbed) {
                continue;
            }
            try {
                grab(node.fd);
                node.grabbed = true;
                Log.i(TAG, "Root reader took " + node.name + " gamepad=" + node.gamepad
                        + " driver=" + node.driver + " exactMatch=" + node.exactMatch);
            } catch (ErrnoException e) {
                if (node.gamepad) {
                    if (e.errno == OsConstants.EBUSY) {
                        return false;
                    }
                    grabFailure = node.name + ": " + e;
                    Log.w(TAG, "Root reader cannot grab " + node.name, e);
                    return false;
                }
                close(node);
                nodes.remove(node);
            } catch (RuntimeException e) {
                if (!node.gamepad) {
                    close(node);
                    nodes.remove(node);
                    continue;
                }
                grabFailure = node.name + ": " + e;
                Log.w(TAG, "Root reader cannot grab " + node.name, e);
                return false;
            }
        }
        if (!capturing()) {
            lateScans = LATE_SCANS;
            report(Ds4RootProtocol.CAPTURING);
            // The sticks may have moved while the controller was only watched.
            pending = true;
        }
        return true;
    }

    private boolean isOpen(Node candidate) {
        for (Node node : nodes) {
            if (node.name.equals(candidate.name)) {
                return true;
            }
        }
        return false;
    }

    private List<Node> find() {
        List<Node> found = new ArrayList<>();
        String[] names = classes.list();
        if (names == null) {
            return found;
        }
        boolean exact = false;
        for (String name : names) {
            Node node = name.startsWith("event") ? describe(name) : null;
            if (node != null) {
                found.add(node);
                exact |= node.exactMatch;
            }
        }
        if (exact) {
            // Leave any other Sony controller to Android.
            for (Iterator<Node> it = found.iterator(); it.hasNext(); ) {
                if (!it.next().exactMatch) {
                    it.remove();
                }
            }
        }
        if (!exact && found.stream().noneMatch(node -> node.gamepad)) {
            // Some kernels/SELinux policies deny the sysfs attributes above even
            // to root; /proc/bus/input/devices carries the same names and keys.
            for (Node node : findInProc()) {
                boolean present = false;
                for (Node candidate : found) {
                    present |= candidate.name.equals(node.name);
                }
                if (!present) {
                    found.add(node);
                }
            }
        }
        return found;
    }

    private List<Node> findInProc() {
        List<Node> found = new ArrayList<>();
        String event = null;
        String name = "";
        String keys = "";
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(procDevices), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    addProcCandidate(found, event, name, keys);
                    event = null;
                    name = "";
                    keys = "";
                } else if (line.startsWith("N: Name=")) {
                    name = line.substring("N: Name=".length()).replace("\"", "").trim();
                } else if (line.startsWith("H: Handlers=")) {
                    for (String handler : line.substring("H: Handlers=".length()).split("\\s+")) {
                        if (handler.startsWith("event")) {
                            event = handler;
                        }
                    }
                } else if (line.startsWith("B: KEY=")) {
                    keys = line.substring("B: KEY=".length());
                }
            }
            addProcCandidate(found, event, name, keys);
        } catch (IOException e) {
            // No fallback available either; the caller stays in WAITING.
        }
        return found;
    }

    private static void addProcCandidate(List<Node> found, String event, String name,
            String keys) {
        if (event == null || name.endsWith("Motion Sensors")
                || !(name.startsWith("Wireless Controller") || name.contains("Sony"))) {
            return;
        }
        boolean gamepad = EvdevDs4State.hasCapability(keys, EvdevDs4State.BTN_SOUTH);
        if (!gamepad && !EvdevDs4State.hasCapability(keys, BTN_TOUCH)) {
            return;
        }
        found.add(new Node(event, gamepad,
                EvdevDs4State.hasCapability(keys, EvdevDs4State.BTN_THUMBR), false));
    }

    /** Returns null unless this is the gamepad or the touchpad of a Sony controller. */
    private Node describe(String event) {
        File device = new File(new File(classes, event), "device");
        String name = attribute(device, "name");
        int vendor;
        try {
            vendor = Integer.parseInt(attribute(device, "id/vendor"), 16);
        } catch (NumberFormatException e) {
            vendor = 0;
        }
        if ((vendor != SONY && !name.startsWith("Wireless Controller"))
                || name.endsWith("Motion Sensors")) {
            return null;
        }
        String keys = attribute(device, "capabilities/key");
        boolean gamepad = EvdevDs4State.hasCapability(keys, EvdevDs4State.BTN_SOUTH);
        if (!gamepad && !EvdevDs4State.hasCapability(keys, BTN_TOUCH)) {
            return null;
        }
        return new Node(event, gamepad,
                EvdevDs4State.hasCapability(keys, EvdevDs4State.BTN_THUMBR),
                attribute(device, "uniq").equalsIgnoreCase(address));
    }

    private static String attribute(File device, String name) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(new File(device, name)), StandardCharsets.UTF_8))) {
            String line = reader.readLine();
            return line == null ? "" : line.trim();
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * Os.ioctlInt passes a pointer to its own int, and EVIOCGRAB only checks that the argument is
     * not null. It is hidden from apps, but app_process does not enforce that list.
     */
    private static void grab(FileDescriptor fd) throws ErrnoException {
        IllegalStateException failure = null;
        for (boolean threeArgs : new boolean[]{false, true}) {
            try {
                Method method = threeArgs
                        ? Os.class.getMethod("ioctlInt", FileDescriptor.class, int.class,
                                int.class)
                        : Os.class.getMethod("ioctlInt", FileDescriptor.class, int.class);
                if (grabWith(method, fd, threeArgs)) {
                    return;
                }
            } catch (NoSuchMethodException e) {
                failure = new IllegalStateException("ioctlInt not found", e);
            }
        }
        try {
            Method declared = Os.class.getDeclaredMethod("ioctlInt", FileDescriptor.class,
                    int.class);
            declared.setAccessible(true);
            if (!grabWith(declared, fd, false)) {
                throw new IllegalStateException("exclusive input call refused");
            }
            return;
        } catch (NoSuchMethodException | RuntimeException e) {
            throw new IllegalStateException("exclusive input not available on this Android",
                    failure != null ? failure : e);
        }
    }

    private static boolean grabWith(Method method, FileDescriptor fd, boolean threeArgs)
            throws ErrnoException {
        try {
            if (threeArgs) {
                method.invoke(null, fd, EVIOCGRAB, 1);
            } else {
                method.invoke(null, fd, EVIOCGRAB);
            }
            return true;
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof ErrnoException) {
                throw (ErrnoException) e.getCause();
            }
            return false;
        } catch (IllegalAccessException | IllegalArgumentException e) {
            return false;
        }
    }

    /** Returns false if the node is gone. */
    private boolean read(Node node) throws IOException {
        int length;
        try {
            length = Os.read(node.fd, events.array(), 0, events.capacity());
        } catch (ErrnoException e) {
            return e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR;
        }
        if (length < EVENT_SIZE) {
            return false;
        }
        for (int end = EVENT_SIZE; node.gamepad && end <= length; end += EVENT_SIZE) {
            // struct input_event: time, then type, code and value in the last eight bytes.
            if (state.event(events.getShort(end - 8), events.getShort(end - 6) & 0xffff,
                    events.getInt(end - 4))) {
                pending = true;
                // Each packet with a button change is sent, so short presses are not merged.
                flush();
            }
        }
        return true;
    }

    private void report(byte next) throws IOException {
        if (next != status) {
            status = next;
            out.write(Ds4RootProtocol.status(next));
        }
    }

    private void flush() throws IOException {
        if (!pending || !capturing()) {
            return;
        }
        int digital = state.digital();
        long now = now();
        if (digital != sentDigital || now - sentAt >= STICK_INTERVAL_MS) {
            out.write(Ds4RootProtocol.input(state.report()));
            sentDigital = digital;
            sentAt = now;
            pending = false;
        }
    }

    private void disconnect() {
        for (Node node : nodes) {
            close(node);
        }
        nodes.clear();
        state = null;
        lateScans = 0;
        pending = false;
        sentDigital = 0;
    }

    private static void close(Node node) {
        if (node.fd != null) {
            try {
                Os.close(node.fd);
            } catch (ErrnoException e) {
                // Already gone with the controller.
            }
            node.fd = null;
        }
    }
}
