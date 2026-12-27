package com.rdapps.gamepad.ds4;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.util.Log;

/**
 * Bounded-rate HID Host reconnect while the DS4 screen is capturing; never unpairs, changes
 * settings, or opens raw sockets. Retries continue for as long as the DS4 is wanted: the old
 * three-attempt cap meant a slow Bluetooth startup could leave the controller unconnected
 * until the app was reopened, which looks like an intermittent failure.
 */
final class NativeDs4Reconnect implements AutoCloseable {
    private static final String TAG = "JCD-DS4-IO";
    private static final int HID_HOST = 4;
    private static final long SLOW_RETRY_MS = 15000;
    private final Context context;
    private final Handler handler;
    private final BluetoothAdapter adapter;
    private final String address;
    private BluetoothProfile host;
    private boolean requesting;
    private boolean wanted;
    private boolean closed;
    private int attempts;

    NativeDs4Reconnect(Context context, Handler handler, String address) {
        this.context = context.getApplicationContext();
        this.handler = handler;
        this.address = address;
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        adapter = manager == null ? null : manager.getAdapter();
    }

    void missing(boolean missing) {
        if (wanted == missing || closed) {
            return;
        }
        wanted = missing;
        handler.removeCallbacks(retry);
        if (missing) {
            attempts = 0;
            handler.postDelayed(retry, 1500);
        }
    }

    void manualRetry() {
        attempts = 0;
        if (wanted && !closed) {
            handler.removeCallbacks(retry);
            handler.post(retry);
        }
    }

    private final Runnable retry = new Runnable() {
        @Override
        public void run() {
            if (!wanted || closed || adapter == null) {
                return;
            }
            try {
                BluetoothDevice peer = adapter.getRemoteDevice(address);
                if (!adapter.isEnabled()
                        || peer.getBondState() != BluetoothDevice.BOND_BONDED) {
                    // Bluetooth restarting or (re)bonding: try again while wanted.
                    handler.postDelayed(this, SLOW_RETRY_MS);
                    return;
                }
                if (host == null) {
                    if (!requesting) {
                        requesting = adapter.getProfileProxy(context,
                                new BluetoothProfile.ServiceListener() {
                                    @Override
                                    public void onServiceConnected(int profile,
                                            BluetoothProfile proxy) {
                                        if (closed) {
                                            adapter.closeProfileProxy(profile, proxy);
                                            return;
                                        }
                                        host = proxy;
                                        requesting = false;
                                        attempts = 0;
                                        handler.removeCallbacks(retry);
                                        if (wanted) {
                                            handler.post(retry);
                                        }
                                    }

                                    @Override
                                    public void onServiceDisconnected(int profile) {
                                        host = null;
                                        requesting = false;
                                    }
                                }, HID_HOST);
                        if (!requesting) {
                            Log.i(TAG, "HID host proxy unavailable");
                            handler.postDelayed(this, SLOW_RETRY_MS);
                            return;
                        }
                    }
                    // If the platform never answers, ask again instead of wedging
                    // on requesting=true (the previous behaviour) or giving up.
                    if (++attempts >= 3) {
                        requesting = false;
                        attempts = 0;
                    }
                    handler.postDelayed(this, 5000);
                    return;
                }
                int state = host.getConnectionState(peer);
                if (state == BluetoothProfile.STATE_DISCONNECTED) {
                    Object result = host.getClass().getMethod("connect", BluetoothDevice.class)
                            .invoke(host, peer);
                    Log.i(TAG, "DS4 reconnect request " + (++attempts) + " accepted=" + result);
                } else {
                    attempts = 0;
                    Log.i(TAG, "DS4 host state=" + state + "; waiting for InputDevice");
                }
                // Keep trying at a slow rate: a refused or silently dropped connect
                // must not end reconnection until the screen is closed.
                handler.postDelayed(this, SLOW_RETRY_MS);
            } catch (Exception e) {
                Log.i(TAG, "Automatic HID Host connect unavailable; use PS / Bluetooth settings: "
                        + e);
                // Transient failures (stack busy, profile restarting) must not end
                // reconnection for the whole session.
                handler.postDelayed(this, SLOW_RETRY_MS);
            }
        }
    };

    @Override
    public void close() {
        closed = true;
        wanted = false;
        handler.removeCallbacks(retry);
        if (host != null) {
            try {
                adapter.closeProfileProxy(HID_HOST, host);
            } catch (RuntimeException ignored) {
                // Already gone with the profile.
            }
        }
        host = null;
    }
}
