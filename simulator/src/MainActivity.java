package dev.hidbridge.switchsim;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.lang.reflect.*;
import java.util.*;

public final class MainActivity extends Activity {
    private static final int HID_HOST=4;
    private final Handler main=new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;
    private BluetoothProfile host;
    private BluetoothDevice selected;
    private TextView status, log;
    private final StringBuilder logs=new StringBuilder();
    private boolean running, requesting;
    private int counter,index;
    private long events,lastEvent;
    @Override public void onCreate(Bundle b){super.onCreate(b);getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);adapter=getSystemService(BluetoothManager.class).getAdapter();
        LinearLayout l=new LinearLayout(this);l.setOrientation(1);l.setPadding(24,16,24,16);
        ScrollView controls=new ScrollView(this);
        LinearLayout buttons=new LinearLayout(this);buttons.setOrientation(1);
        controls.addView(buttons);
        status=new TextView(this);status.setTextSize(18);l.addView(status);
        add(buttons,"1. Scegli A53 / Pro Controller associato",this::choose);
        add(buttons,"2. Verifica profilo HID Host",this::probe);
        add(buttons,"3. Avvia negoziazione Nintendo",this::start);
        add(buttons,"Invia richiesta singola 0x02 (info)",()->send(new int[]{2}));
        add(buttons,"Modalità input Android 0x3F",()->{running=false;send(new int[]{3,0x3f});note("Muovi i comandi: in questa modalità Android può leggere gli input standard.");});
        add(buttons,"Modalità Nintendo 0x30",()->{running=false;send(new int[]{3,0x30});note("Report vendor: nessun evento Android non implica perdita Bluetooth.");});
        add(buttons,"Attiva IMU",()->send(new int[]{0x40,1}));
        add(buttons,"Player LED 2",()->send(new int[]{0x30,2}));
        add(buttons,"Test vibrazione breve",this::rumbleTest);
        add(buttons,"Stop sequenza",()->{running=false;note("Sequenza fermata");});
        add(buttons,"Copia log",()->((ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("Switch simulator",logs.toString())));
        l.addView(controls,new LinearLayout.LayoutParams(-1,0,1));
        ScrollView s=new ScrollView(this);log=new TextView(this);log.setTextIsSelectable(true);s.addView(log);l.addView(s,new LinearLayout.LayoutParams(-1,0,1));setContentView(l);update();
        if(Build.VERSION.SDK_INT>=31&&!allowed())requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT},1);
        note("Simulator HID, nessun root. Associa il telefono, poi scegli il tablet come ricevitore test in JoyConDroid. L'app rileva solo gli input Android, non i report vendor grezzi. Usa 0x3F per testare gli input Android, 0x30 per il protocollo Nintendo. Verifica gli ACK dai log A53 o da HCI sul tablet.");
    }
    private void add(LinearLayout l,String t,Runnable r){Button b=new Button(this);b.setText(t);b.setAllCaps(false);b.setOnClickListener(v->{try{r.run();}catch(Exception e){note("Errore: "+e);}});l.addView(b);}
    private boolean allowed(){return Build.VERSION.SDK_INT<31||checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED;}
    private boolean ready(){if(adapter==null||!allowed()||!adapter.isEnabled()){note("Accendi Bluetooth e concedi permessi");return false;}return true;}
    private void note(String t){if(isDestroyed())return;String line=String.format(Locale.ROOT,"%tT %s\n",new Date(),t);logs.append(line);if(logs.length()>23000)logs.delete(0,logs.length()-20000);log.setText(logs);android.util.Log.i("SwitchHidSim",t);}
    private void update(){status.setText("Switch HID Simulator\nHost: "+(host==null?"non pronto":"pronto")+" | Ricevitore: "+(selected==null?"-":selected.getAddress()));}
    private void choose(){if(!ready())return;ArrayList<BluetoothDevice> list=new ArrayList<>(adapter.getBondedDevices());if(list.isEmpty()){note("Associa prima l'A53 nelle impostazioni Bluetooth");return;}String[] labels=new String[list.size()];for(int i=0;i<list.size();i++){BluetoothDevice d=list.get(i);labels[i]=d.getName()+"  "+d.getAddress();}
        new AlertDialog.Builder(this).setTitle("Seleziona esclusivamente il telefono con JoyConDroid").setItems(labels,(d,i)->{running=false;selected=list.get(i);counter=0;update();note("Selezionato: "+selected.getName());probe();}).show();}
    private void probe(){if(!ready())return;if(host!=null){inspect();return;}if(requesting)return;requesting=true;
        boolean result=adapter.getProfileProxy(this,new BluetoothProfile.ServiceListener(){public void onServiceConnected(int p,BluetoothProfile proxy){requesting=false;if(isDestroyed()){adapter.closeProfileProxy(p,proxy);return;}host=proxy;update();inspect();}public void onServiceDisconnected(int p){host=null;requesting=false;running=false;update();note("HID Host disconnesso");}},HID_HOST);
        if(!result){requesting=false;note("Proxy HID Host non disponibile");}else note("Richiesta proxy HID Host=true");}
    private void inspect(){try{note("Host implementazione: "+host.getClass().getName());if(selected!=null)note("Stato connessione HID: "+host.getConnectionState(selected)+" (2=connesso)");host.getClass().getMethod("sendData",BluetoothDevice.class,String.class);note("sendData disponibile; verifica effettiva al primo invio");}catch(Exception e){note("API nascosta non accessibile: "+e+". Vedi README (ADB temporaneo; no root).");}}
    private boolean send(int[] sub){if(!ready()||host==null||selected==null){note("Seleziona A53 e verifica host prima del test");return false;}
        try{int state=host.getConnectionState(selected);if(state!=BluetoothProfile.STATE_CONNECTED){note("HID non connesso: state="+state+". Collega il tablet da JoyConDroid.");return false;}
            byte[] data=Packets.command(counter++,sub);String hex=Packets.hex(data);Method method=host.getClass().getMethod("sendData",BluetoothDevice.class,String.class);Object result=method.invoke(host,selected,hex);
            note(String.format(Locale.ROOT,"TX sub=%02X richiesto=%s %s",sub[0],result,hex));return Boolean.TRUE.equals(result);
        }catch(InvocationTargetException e){note("sendData rifiutato: "+e.getCause());return false;}catch(Exception e){note("sendData non disponibile: "+e+" (vedi README)");return false;}}
    private void rumbleTest(){
        if(running){note("Ferma la negoziazione prima del test");return;}
        if(!send(new int[]{0x48,1}))return;
        BluetoothDevice target=selected;
        sendRumble(target,true);
        main.postDelayed(()->sendRumble(target,false),220);
    }
    private void sendRumble(BluetoothDevice target,boolean on){
        if(!ready()||host==null||target==null||!target.equals(selected))return;
        try{
            byte[] data=Packets.rumble(counter++,on);
            Object result=host.getClass().getMethod("sendData",BluetoothDevice.class,String.class)
                    .invoke(host,target,Packets.hex(data));
            note("Rumble "+(on?"ON":"OFF")+" richiesto="+result);
        }catch(Exception e){note("Rumble TX non disponibile: "+e);}
    }
    private void start(){if(running)return;if(host==null||selected==null){note("Prima scegli A53 e verifica il profilo");return;}running=true;index=0;counter=0;note("Sequenza di test, non replica esatta del firmware Switch. Solo richieste non distruttive.");main.post(this::step);}
    private void step(){if(!running||isDestroyed())return;if(index>=Packets.COMMANDS.length){running=false;note("Richieste completate. NON prova gli ACK: verifica JCD-SwitchSim su A53. Muovi stick e tasti DS4.");return;}if(!send(Packets.COMMANDS[index++])){running=false;note("Sequenza interrotta");return;}main.postDelayed(this::step,900);}
    private void input(){events++;long now=SystemClock.elapsedRealtime();if(now-lastEvent>=1000){lastEvent=now;note("Android input events="+events+" (solo report esposti dal sistema)");}}
    private boolean remoteInput(InputEvent e){InputDevice d=e.getDevice();return d!=null&&!d.isVirtual()&&((d.getSources()&InputDevice.SOURCE_GAMEPAD)==InputDevice.SOURCE_GAMEPAD||(d.getSources()&InputDevice.SOURCE_JOYSTICK)==InputDevice.SOURCE_JOYSTICK);}
    @Override public boolean dispatchKeyEvent(KeyEvent e){if(remoteInput(e)){input();return true;}return super.dispatchKeyEvent(e);}
    @Override public boolean dispatchGenericMotionEvent(MotionEvent e){if(remoteInput(e)&&(e.getSource()&InputDevice.SOURCE_JOYSTICK)==InputDevice.SOURCE_JOYSTICK){input();return true;}return super.dispatchGenericMotionEvent(e);}
    @Override protected void onDestroy(){running=false;main.removeCallbacksAndMessages(null);if(host!=null)adapter.closeProfileProxy(HID_HOST,host);super.onDestroy();}
}
