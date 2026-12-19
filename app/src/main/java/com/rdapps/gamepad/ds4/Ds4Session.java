package com.rdapps.gamepad.ds4;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHidDevice;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.os.SystemClock;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Owns both raw controller sockets. Never registers or modifies the receiver HID app. */
public final class Ds4Session implements AutoCloseable {
    private final BluetoothDevice source;
    private final BluetoothHidDevice hid;
    private final Consumer<Ds4Report> reports;
    private final Consumer<String> status;
    private volatile boolean closed;
    private volatile Attempt active;
    private volatile long vibrationUntil;
    private volatile int weak,strong,r,g=64,b;
    private final ScheduledExecutorService timer=Executors.newScheduledThreadPool(2);
    private Thread worker;

    public Ds4Session(BluetoothDevice source,BluetoothHidDevice hid,
                      Consumer<Ds4Report> reports,Consumer<String> status) {
        this.source=source;this.hid=hid;this.reports=reports;this.status=status;
    }

    private static final class Attempt {
        volatile BluetoothSocket c,i;
        volatile long deadline=SystemClock.elapsedRealtime()+20000,lastValid;
        volatile boolean done;
        final Object txLock = new Object();
        synchronized void attach(BluetoothSocket s,boolean control) throws IOException {
            if(done){s.close();throw new IOException("Attempt stopped");}
            if(control)c=s;else i=s;
        }
        synchronized void abort() { if(done)return;done=true;closeSocket(c);closeSocket(i); }
        void tx(byte[] p)throws IOException {
            synchronized (txLock) {
                if(done||i==null)throw new IOException("Socket closed");
                i.getOutputStream().write(p);
            }
        }
    }

    private static void closeSocket(BluetoothSocket s) {
        if(s!=null)try{s.close();}catch(IOException ignored){}
    }

    private void update(String s) { Log.i("JCD-Ds4",s);if(!closed)status.accept(s); }
    public synchronized void start() {
        if(closed||worker!=null)return;
        worker=new Thread(this::run,"jcd-ds4");worker.start();
    }

    public void rumble(int left,int right) {
        strong=Math.max(0,Math.min(255,left));weak=Math.max(0,Math.min(255,right));
        vibrationUntil=SystemClock.elapsedRealtime()+180;
    }

    public void color(int red,int green,int blue) {r=red;g=green;b=blue;}

    private void run() {
        try {
            Method open=BluetoothDevice.class.getMethod("createL2capSocket",int.class);
            for(int count=1;count<=4&&!closed;count++){
                if(count>1)Thread.sleep(2000);
                if(closed)break;
                int state=hid.getConnectionState(source);
                if(state==BluetoothProfile.STATE_CONNECTED||state==BluetoothProfile.STATE_CONNECTING){
                    hid.disconnect(source);
                    for(int i=0;i<10&&!closed&&hid.getConnectionState(source)!=BluetoothProfile.STATE_DISCONNECTED;i++)Thread.sleep(200);
                    if(hid.getConnectionState(source)!=BluetoothProfile.STATE_DISCONNECTED)continue;
                }
                Attempt a=new Attempt();active=a;
                if(closed){a.abort();break;}
                update("DS4: tentativo "+count+"/4; premi PS o SHARE+PS");
                ScheduledFuture<?> watchdog=null,retry=null,feedback=null;
                try {
                    watchdog=timer.scheduleAtFixedRate(()->{
                        long now=SystemClock.elapsedRealtime();
                        if(!closed&&!a.done&&(a.lastValid==0?now>=a.deadline:now-a.lastValid>=5000)){
                            update("DS4: timeout, riconnessione");a.abort();
                        }
                    },250,250,TimeUnit.MILLISECONDS);
                    BluetoothSocket c=(BluetoothSocket)open.invoke(source,0x11);
                    a.attach(c,true);c.connect();
                    if(a.done||closed)continue;
                    a.deadline=SystemClock.elapsedRealtime()+12000;
                    BluetoothSocket i=(BluetoothSocket)open.invoke(source,0x13);
                    a.attach(i,false);i.connect();
                    if(a.done||closed)continue;
                    a.deadline=SystemClock.elapsedRealtime()+9000;
                    Thread control=new Thread(()->{
                        try {
                            InputStream input=c.getInputStream();byte[] bytes=new byte[512];
                            while(!a.done&&!closed&&input.read(bytes)>0){}
                        } catch(IOException ignored){} finally {a.abort();}
                    },"jcd-ds4-control");control.start();
                    Thread.sleep(250);
                    a.tx(Ds4Report.output(2,0,0,r,g,b));
                    c.getOutputStream().write(new byte[]{0x43,0x02});
                    retry=timer.schedule(()->{
                        if(!closed&&!a.done&&a.lastValid==0)try{
                            a.tx(Ds4Report.output(2,0,0,r,g,b));
                        }catch(IOException e){a.abort();}
                    },3000,TimeUnit.MILLISECONDS);
                    feedback=timer.scheduleAtFixedRate(()->{
                        if(closed||a.done||a.lastValid==0)return;
                        boolean rumble=SystemClock.elapsedRealtime()<vibrationUntil;
                        try{a.tx(Ds4Report.output(7,rumble?weak:0,rumble?strong:0,r,g,b));}
                        catch(IOException e){a.abort();}
                    },40,40,TimeUnit.MILLISECONDS);
                    byte[] data=new byte[2048];InputStream in=i.getInputStream();int n;
                    while(!closed&&!a.done&&(n=in.read(data))>0){
                        Ds4Report report=Ds4Report.parse(data,n);
                        if(report!=null){
                            boolean first=a.lastValid==0;a.lastValid=SystemClock.elapsedRealtime();
                            if(first)update("DS4: STREAM OK");
                            if(!closed&&!a.done)reports.accept(report);
                        }
                    }
                }catch(Exception e){if(!closed)update("DS4: "+e);}
                finally {
                    if(watchdog!=null)watchdog.cancel(false);
                    if(retry!=null)retry.cancel(false);
                    if(feedback!=null)feedback.cancel(false);
                    a.abort();active=null;rumble(0,0);
                    if(!closed)reports.accept(Ds4Report.neutral());
                }
            }
            if(!closed)update("DS4: tentativi esauriti; usa Riconnetti");
        }catch(Exception e){if(!closed)update("DS4: "+e);}
        finally{timer.shutdownNow();if(!closed)reports.accept(Ds4Report.neutral());}
    }

    @Override public synchronized void close(){
        closed=true;Attempt a=active;if(a!=null)a.abort();
        timer.shutdownNow();if(worker!=null)worker.interrupt();
    }
}
