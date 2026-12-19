package com.rdapps.gamepad.ds4;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.util.Log;

/** Optional bounded HID Host reconnect; never unpairs, changes settings, or opens raw sockets. */
final class NativeDs4Reconnect implements AutoCloseable {
    private static final String TAG="JCD-DS4-IO";
    private static final int HID_HOST=4;
    private final Context context;
    private final Handler handler;
    private final BluetoothAdapter adapter;
    private final String address;
    private BluetoothProfile host;
    private boolean requesting, wanted, blocked, closed;
    private int attempts;

    NativeDs4Reconnect(Context context,Handler handler,String address) {
        this.context=context.getApplicationContext();this.handler=handler;this.address=address;
        BluetoothManager manager=context.getSystemService(BluetoothManager.class);
        adapter=manager==null?null:manager.getAdapter();
    }

    void missing(boolean missing) {
        if(wanted==missing || closed) return;
        wanted=missing; handler.removeCallbacks(retry);
        if(missing) { attempts=0; handler.postDelayed(retry,1500); }
    }

    void manualRetry() {
        attempts=0; blocked=false;
        if(wanted && !closed) { handler.removeCallbacks(retry); handler.post(retry); }
    }

    private final Runnable retry=new Runnable() {
        public void run() {
            if(!wanted || closed || blocked || adapter==null || attempts>=3) return;
            try {
                BluetoothDevice peer=adapter.getRemoteDevice(address);
                if(!adapter.isEnabled() || peer.getBondState()!=BluetoothDevice.BOND_BONDED) return;
                if(host==null) {
                    if(!requesting) {
                        requesting=adapter.getProfileProxy(context,new BluetoothProfile.ServiceListener() {
                            public void onServiceConnected(int profile,BluetoothProfile proxy) {
                                if(closed) { adapter.closeProfileProxy(profile,proxy); return; }
                                host=proxy;requesting=false;
                                handler.removeCallbacks(retry);
                                if(wanted) handler.post(retry);
                            }
                            public void onServiceDisconnected(int profile) {host=null;requesting=false;}
                        },HID_HOST);
                        if(!requesting) { blocked=true; Log.i(TAG,"HID host proxy unavailable"); return; }
                    }
                    // If the platform never calls ServiceListener, do not spin indefinitely.
                    attempts++;
                    if(attempts<3 && wanted) handler.postDelayed(this,5000);
                    else Log.i(TAG,"HID Host proxy timed out; use Bluetooth settings");
                    return;
                }
                int state=host.getConnectionState(peer);
                attempts++;
                if(state==BluetoothProfile.STATE_DISCONNECTED) {
                    Object result=host.getClass().getMethod("connect",BluetoothDevice.class).invoke(host,peer);
                    Log.i(TAG,"DS4 reconnect request "+attempts+"/3 accepted="+result);
                } else Log.i(TAG,"DS4 host state="+state+"; waiting for InputDevice");
                if(attempts<3 && wanted) handler.postDelayed(this,5000);
            } catch(Exception e) {
                blocked=true;
                Log.i(TAG,"Automatic HID Host connect unavailable; use PS / Bluetooth settings: "+e);
            }
        }
    };

    @Override public void close() {
        closed=true;wanted=false;handler.removeCallbacks(retry);
        if(host!=null) try {adapter.closeProfileProxy(HID_HOST,host);}catch(RuntimeException ignored){}
        host=null;
    }
}
