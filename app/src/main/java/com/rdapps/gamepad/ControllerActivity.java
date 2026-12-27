package com.rdapps.gamepad;

import static android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE;
import static android.bluetooth.BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE;
import static android.bluetooth.BluetoothAdapter.STATE_OFF;
import static android.bluetooth.BluetoothAdapter.STATE_ON;
import static android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF;
import static android.bluetooth.BluetoothAdapter.STATE_TURNING_ON;
import static com.rdapps.gamepad.log.JoyConLog.log;
import static com.rdapps.gamepad.protocol.ControllerType.LEFT_JOYCON;
import static com.rdapps.gamepad.protocol.ControllerType.PRO_CONTROLLER;
import static com.rdapps.gamepad.protocol.ControllerType.RIGHT_JOYCON;
import static com.rdapps.gamepad.toast.ToastHelper.missingPermission;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import com.rdapps.gamepad.ds4.Ds4BackgroundInput;
import com.rdapps.gamepad.ds4.Ds4Feedback;
import com.rdapps.gamepad.led.LedState;
import com.rdapps.gamepad.log.JoyConLog;
import com.rdapps.gamepad.nintendoswitch.ControllerFragment;
import com.rdapps.gamepad.nintendoswitch.CustomFragment;
import com.rdapps.gamepad.nintendoswitch.LeftJoyConFragment;
import com.rdapps.gamepad.nintendoswitch.ProControllerFragment;
import com.rdapps.gamepad.nintendoswitch.RightJoyConFragment;
import com.rdapps.gamepad.protocol.ControllerType;
import com.rdapps.gamepad.protocol.JoyController;
import com.rdapps.gamepad.service.BluetoothBroadcastReceiver;
import com.rdapps.gamepad.service.BluetoothControllerService;
import com.rdapps.gamepad.service.BluetoothControllerService.BluetoothControllerServiceBinder;
import com.rdapps.gamepad.toast.ToastHelper;
import com.rdapps.gamepad.util.EventUtils;
import com.rdapps.gamepad.util.PreferenceUtils;
import java.util.Objects;

public class ControllerActivity extends AppCompatActivity {

    public static final String CONTROLLER_FRAGMENT_TAG = "CONTROLLER_FRAGMENT_TAG";
    public static final String CONTROLLER_TYPE = "CONTROLLER_TYPE";
    public static final String DS4_ADDRESS = "DS4_ADDRESS";
    public static final String DS4_SWAP = "DS4_SWAP";
    private android.widget.TextView ds4Status;
    private com.rdapps.gamepad.ds4.NativeDs4Input nativeDs4;
    private Integer ds4Color;
    private boolean ds4Stopped;
    private boolean ds4Resumed;
    private boolean ds4Capturing;
    private android.widget.Button ds4BackgroundButton;

    public void ds4Rumble(int left,int right) {
        runOnUiThread(() -> { if(nativeDs4!=null && !ds4Stopped) nativeDs4.rumble(left,right); });
    }

    public void ds4Color(int rgb) {
        runOnUiThread(() -> {
            ds4Color = rgb;
            if (nativeDs4 != null && !ds4Stopped) {
                nativeDs4.color(rgb);
            }
        });
    }

    /** Shows who reads the DS4 now: this screen, or background input in the service. */
    public void updateDs4Capture() {
        if (nativeDs4 == null) {
            return;
        }
        BluetoothControllerService service = bluetoothControllerService;
        boolean background = service != null && service.getDs4Background() != null;
        boolean capture = ds4Resumed && !ds4Stopped && !background;
        if (capture != ds4Capturing) {
            ds4Capturing = capture;
            nativeDs4.setActive(capture);
            if (capture && ds4Color != null) {
                nativeDs4.color(ds4Color);
            }
        }
        ds4BackgroundButton.setText(PreferenceUtils.isDs4BackgroundEnabled(this)
                ? R.string.ds4_background_on : R.string.ds4_background_off);
        if (background) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else if (!BuildConfig.VM) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private Ds4Feedback ds4Feedback() {
        BluetoothControllerService service = bluetoothControllerService;
        Ds4Feedback background = service == null ? null : service.getDs4Background();
        return background == null ? nativeDs4 : background;
    }

    public void showDs4Status(String status) {
        runOnUiThread(() -> { if (ds4Status != null) ds4Status.setText(status); });
    }
    public static final String CUSTOM_UI = "CUSTOM_UI";
    public static final String CUSTOM_UI_URL = "CUSTOM_UI_URL";

    private static final String TAG = ControllerActivity.class.getName();

    private BluetoothAdapter bluetoothAdapter;

    private BluetoothBroadcastReceiver bluetoothBroadcastReceiver;
    private ControllerFragment controllerFragment;
    private ControllerType controllerType;

    private BluetoothControllerService bluetoothControllerService;

    private boolean askingDiscoverable;

    private final ActivityResultLauncher<Intent> requestBtEnableResultLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                    result -> {
                        if (result.getResultCode() == RESULT_CANCELED) {
                            Toast.makeText(getApplicationContext(), R.string.bt_enable_canceled,
                                    Toast.LENGTH_LONG).show();
                        }
                    });

    private final ActivityResultLauncher<Intent> requestBtDiscoveryResultLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                    result -> {
                        if (result.getResultCode() == RESULT_CANCELED) {
                            Toast.makeText(getApplicationContext(), R.string.bt_discovery_canceled,
                                    Toast.LENGTH_LONG).show();
                        }
                    });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (!BuildConfig.VM) {
            requestWindowFeature(Window.FEATURE_NO_TITLE);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            enableFullscreen();
        }

        setContentView(R.layout.activity_left_joycon);

        Intent intent = getIntent();
        // Get Controller Type From Extras
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            controllerType = intent.getSerializableExtra(CONTROLLER_TYPE, ControllerType.class);
        } else {
            @SuppressWarnings("deprecation")
            ControllerType deprecatedType =
                    (ControllerType) intent.getSerializableExtra(CONTROLLER_TYPE);
            controllerType = deprecatedType;
        }
        if (controllerType == null) {
            controllerType = PRO_CONTROLLER;
        }

        if (intent.getStringExtra(DS4_ADDRESS) != null) {
            nativeDs4 = new com.rdapps.gamepad.ds4.NativeDs4Input(this, intent.getStringExtra(DS4_ADDRESS), report -> {
                if (bluetoothControllerService != null) bluetoothControllerService.submitNativeDs4(report);
                else android.util.Log.i("JCD-NativeDs4", "Input sink: controller service not bound");
            });
            android.widget.FrameLayout content = findViewById(R.id.content_fragment);
            android.widget.LinearLayout root = (android.widget.LinearLayout) content.getParent();
            root.setOrientation(android.widget.LinearLayout.VERTICAL);
            content.setLayoutParams(new android.widget.LinearLayout.LayoutParams(-1, 0, 1));
            android.widget.LinearLayout bar = new android.widget.LinearLayout(this);
            ds4Status = new android.widget.TextView(this);
            ds4Status.setText("DS4: waiting for HID registration");
            bar.addView(ds4Status, new android.widget.LinearLayout.LayoutParams(0, -2, 1));
            android.widget.Button reconnect = new android.widget.Button(this);
            reconnect.setText("Resume DS4 input");
            reconnect.setOnClickListener(v -> resumeDs4(false));
            bar.addView(reconnect);
            android.widget.Button stop = new android.widget.Button(this);
            stop.setText("Stop DS4");
            stop.setOnClickListener(v -> {
                ds4Stopped=true;
                updateDs4Capture();
                if (bluetoothControllerService != null) bluetoothControllerService.stopDs4();
            });
            bar.addView(stop);
            root.addView(bar, 0);
            ds4BackgroundButton = new android.widget.Button(this);
            ds4BackgroundButton.setOnClickListener(v -> toggleDs4Background());
            if (Ds4BackgroundInput.isSupported()) {
                root.addView(ds4BackgroundButton, 1);
            }
            updateDs4Capture();
            android.widget.Button simulator = new android.widget.Button(this);
            simulator.setText("Switch simulator (test receiver)");
            simulator.setOnClickListener(v -> chooseSimulatorReceiver());
            root.addView(simulator, root.indexOfChild(content));
            android.widget.Button feedback = new android.widget.Button(this);
            feedback.setText("DS4 feedback / report rate");
            feedback.setOnClickListener(v -> new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("DualShock 4 diagnostics")
                    .setItems(new String[]{"Test vibration","LED blue","LED red","LED green","15 reports/s","30 reports/s","60 reports/s","Calibrate stationary gyroscope","Root/background diagnostics"},(d,i)-> {
                        if(nativeDs4==null || ds4Stopped) return;
                        if(i==0) new android.os.Handler(getMainLooper()).postDelayed(() -> { if(nativeDs4!=null && !ds4Stopped) ds4Feedback().rumble(180,120); },400);
                        else if(i<4) {
                            ds4Color=new int[]{0xff0000ff,0xffff0000,0xff00ff00}[i-1];
                            ds4Feedback().color(ds4Color);
                        } else if(i==7) {
                            android.widget.Toast.makeText(this,"Place the controller on a stable surface for 3 seconds",android.widget.Toast.LENGTH_LONG).show();
                            new android.os.Handler(getMainLooper()).postDelayed(()->{
                                if(nativeDs4!=null && !ds4Stopped)ds4Feedback().calibrateGyro(message->
                                        android.widget.Toast.makeText(this,message,android.widget.Toast.LENGTH_LONG).show());
                            },500);
                        } else if(i==8) {
                            showDs4Diagnostics();
                        } else if(bluetoothControllerService!=null) {
                            bluetoothControllerService.setDs4PacketRate(new int[]{15,30,60}[i-4]);
                        }
                    }).show());
            root.addView(feedback, root.indexOfChild(content));
        }

        boolean customUi = intent.getBooleanExtra(CUSTOM_UI, false);

        //Initialize Bluetooth Adapter
        initializeBluetooth();
        if (Objects.isNull(bluetoothAdapter)) {
            ToastHelper.bluetoothNotAvailable(getApplicationContext());
            finish();
            return;
        }

        FragmentManager supportFragmentManager = getSupportFragmentManager();
        FragmentTransaction transaction = supportFragmentManager.beginTransaction();

        if (customUi) {
            String url = intent.getStringExtra(CUSTOM_UI_URL);
            controllerFragment = CustomFragment.getInstance(url);
        } else {
            if (controllerType == LEFT_JOYCON) {
                controllerFragment = new LeftJoyConFragment();
            } else if (controllerType == RIGHT_JOYCON) {
                controllerFragment = new RightJoyConFragment();
            } else {
                controllerFragment = new ProControllerFragment();
            }
        }

        bluetoothControllerService = null;
        transaction.replace(R.id.content_fragment, controllerFragment, CONTROLLER_FRAGMENT_TAG);
        transaction.commit();

        askingDiscoverable = false;
    }

    private void showDs4Diagnostics() {
        new Thread(() -> {
            StringBuilder text = new StringBuilder();
            text.append("Status: ")
                    .append(ds4Status == null ? "?" : ds4Status.getText()).append('\n');
            text.append("Reports/s: ").append(bluetoothControllerService == null
                    ? "?" : bluetoothControllerService.getDs4PacketRate()).append('\n');
            text.append("su -c id: ").append(rootId()).append('\n');
            text.append("/dev/btlinkmode: ").append(readDiagnostic("/dev/btlinkmode"))
                    .append('\n');
            text.append("/dev/btaddr: ").append(readDiagnostic("/dev/btaddr"));
            android.util.Log.i("JCD-NativeDs4", "Diagnostics:\n" + text);
            runOnUiThread(() -> new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Background diagnostics")
                    .setMessage(text.toString())
                    .setPositiveButton(android.R.string.ok, null)
                    .show());
        }, "jcd-diagnostics").start();
    }

    private static String rootId() {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", "id").redirectErrorStream(true).start();
            if (!process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS)) {
                return "timed out (root prompt not answered?)";
            }
            String text = new String(process.getInputStream().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8).trim();
            int newline = text.indexOf('\n');
            return newline >= 0 ? text.substring(0, newline).trim() : text;
        } catch (Exception e) {
            return "failed: " + e;
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }

    private static String readDiagnostic(String path) {
        try {
            String text = new String(java.nio.file.Files.readAllBytes(
                    java.nio.file.Paths.get(path)), java.nio.charset.StandardCharsets.UTF_8)
                    .trim();
            int newline = text.indexOf('\n');
            return newline >= 0 ? text.substring(0, newline).trim() : text;
        } catch (Exception e) {
            return "unreadable: " + e;
        }
    }

    private void toggleDs4Background() {
        if (bluetoothControllerService != null) {
            bluetoothControllerService.setDs4BackgroundEnabled(
                    !bluetoothControllerService.isDs4BackgroundEnabled());
        }
    }

    private void resumeDs4(boolean tryAnyway) {
        ds4Stopped = false;
        if (bluetoothControllerService != null
                && !bluetoothControllerService.resumeDs4(tryAnyway)) {
            explainDualRoleBlocked();
            return;
        }
        if (nativeDs4 != null) {
            updateDs4Capture();
            if (!nativeDs4.hasSource()) {
                nativeDs4.retryConnection();
                Toast.makeText(this, "Press PS or connect the paired DS4 in Bluetooth settings",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    private void explainDualRoleBlocked() {
        String error = bluetoothControllerService.getDualRoleRepairError();
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle("Dual-role Bluetooth is not active")
                .setMessage("Without the v4 patch Android disconnects the DualShock 4 as soon as "
                        + "JoyConDroid starts acting as a controller, and rejects it afterwards. "
                        + "JoyConDroid has released Bluetooth HID: press PS and the DS4 can "
                        + "reconnect to this phone."
                        + (error == null ? "" : "\n\nAutomatic repair: " + error)
                        + "\n\nDetails: "
                        + "/data/adb/modules/jcd_ds4_dual_role_a53/last-boot.log")
                .setNeutralButton("Try anyway", (d, which) -> resumeDs4(true));
        if (bluetoothControllerService.canRepairDualRole()) {
            dialog.setNegativeButton("Keep DS4 on phone", null)
                    .setPositiveButton("Repair now",
                            (d, which) -> bluetoothControllerService.repairDualRole());
        } else {
            dialog.setPositiveButton("Keep DS4 on phone", null);
        }
        dialog.show();
    }

    private void chooseSimulatorReceiver() {
        if (bluetoothControllerService == null || bluetoothAdapter == null) return;
        try {
            java.util.List<BluetoothDevice> devices = new java.util.ArrayList<>();
            String source = getIntent().getStringExtra(DS4_ADDRESS);
            for (BluetoothDevice device : bluetoothAdapter.getBondedDevices()) {
                if (!device.getAddress().equalsIgnoreCase(source)) devices.add(device);
            }
            if (devices.isEmpty()) { Toast.makeText(this, "Pair the test receiver first", Toast.LENGTH_LONG).show(); return; }
            String[] labels = devices.stream().map(d -> d.getName() + " (" + d.getAddress() + ")").toArray(String[]::new);
            new AlertDialog.Builder(this).setTitle("Choose only the test tablet / PC")
                    .setItems(labels, (dialog, index) -> bluetoothControllerService.selectSimulatorReceiver(devices.get(index)))
                    .show();
        } catch (SecurityException e) { Toast.makeText(this, "Bluetooth permission required", Toast.LENGTH_LONG).show(); }
    }

    private void initializeBluetooth() {
        this.bluetoothAdapter = getApplicationContext().getSystemService(BluetoothManager.class)
                .getAdapter();
        IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(BluetoothAdapter.ACTION_SCAN_MODE_CHANGED);
        intentFilter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        intentFilter.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        bluetoothBroadcastReceiver =
                new BluetoothBroadcastReceiver(new BluetoothBroadcastReceiverListener());
        registerReceiver(bluetoothBroadcastReceiver, intentFilter);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        log(TAG, "Config Changed");
    }

    @Override
    public void onStart() {
        super.onStart();
        if (Objects.isNull(bluetoothAdapter)) {
            return;
        }
        pair();
    }

    @Override
    public void onDestroy() {
        if (nativeDs4 != null) { nativeDs4.close(); nativeDs4 = null; }
        super.onDestroy();

        if (isBound) {
            try {
                if (bluetoothControllerService != null) bluetoothControllerService.setControllerActivity(null);
                unbindService(serviceConnection);
            } catch (Exception e) {
                JoyConLog.log(TAG, "Unbound crash: ", e);
            }
            isBound = false;
        }

        if (Objects.isNull(bluetoothAdapter)) {
            return;
        }

        if (Objects.nonNull(bluetoothBroadcastReceiver)) {
            unregisterReceiver(bluetoothBroadcastReceiver);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        ds4Resumed = true;
        updateDs4Capture();
    }

    @Override protected void onPause() {
        ds4Resumed = false;
        updateDs4Capture();
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (nativeDs4 != null) {
            nativeDs4.focusChanged(hasFocus);
            if(hasFocus && ds4Color!=null && !ds4Stopped) nativeDs4.color(ds4Color);
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (nativeDs4 != null && nativeDs4.key(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if(nativeDs4!=null && nativeDs4.touch(event)) return true;
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (nativeDs4 != null && nativeDs4.motion(event)) return true;
        return super.dispatchGenericMotionEvent(event);
    }

    private void pair() {
        if (!bluetoothAdapter.isEnabled()) {
            try {
                Intent enableIntent = new Intent(ACTION_REQUEST_ENABLE);
                requestBtEnableResultLauncher.launch(enableIntent);
            } catch (SecurityException ex) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    missingPermission(getApplicationContext(),
                            Manifest.permission.BLUETOOTH_CONNECT);
                    log(TAG, "Missing permission", ex);
                }
            }
        } else {
            setupHidService();
        }
    }

    private boolean isBound = false;
    private final ServiceConnection serviceConnection = new ServiceConnection() {
        @Override
        public void onServiceConnected(ComponentName name, IBinder service) {
            log(TAG, name.getClassName());
            bluetoothControllerService = ((BluetoothControllerServiceBinder) service).getService();
            completeBind();
            isBound = true;
        }

        @Override
        public void onServiceDisconnected(ComponentName name) {
            log(TAG, name.getClassName());
            bluetoothControllerService = null;
        }
    };

    private void setupHidService() {
        Intent controllerIntent =
                new Intent(getApplicationContext(), BluetoothControllerService.class);
        controllerIntent.putExtra(BluetoothControllerService.DEVICE_TYPE, controllerType);
        controllerIntent.putExtra(DS4_ADDRESS, getIntent().getStringExtra(DS4_ADDRESS));
        controllerIntent.putExtra(DS4_SWAP, getIntent().getBooleanExtra(DS4_SWAP, false));
        startService(controllerIntent);
        bindService(controllerIntent, serviceConnection, BIND_AUTO_CREATE);
    }


    private void completeBind() {
        bluetoothControllerService.setControllerActivity(this);
        updateDs4Capture();
        JoyController device = bluetoothControllerService.getDevice();
        controllerFragment.setDevice(device);
        controllerFragment.registerAccelerometerListener();
        controllerFragment.registerGyroscopeListener();
    }


    public void startHidDeviceDiscovery() {
        try {
            if (bluetoothAdapter.getScanMode() != SCAN_MODE_CONNECTABLE_DISCOVERABLE
                    && !askingDiscoverable) {
                startDiscoverable(60);
            }
        } catch (SecurityException ex) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                missingPermission(getApplicationContext(), Manifest.permission.BLUETOOTH_SCAN);
                log(TAG, "Missing permission", ex);
            }
        }
    }

    public void stopHidDeviceDiscovery() {
        try {
            if (bluetoothAdapter.getScanMode() == SCAN_MODE_CONNECTABLE_DISCOVERABLE
                    && askingDiscoverable) {
                startDiscoverable(1);
                askingDiscoverable = false;
            }
        } catch (SecurityException ex) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                missingPermission(getApplicationContext(), Manifest.permission.BLUETOOTH_SCAN);
                log(TAG, "Missing permission", ex);
            }
        }
    }

    private void startDiscoverable(int duration) {
        try {
            Intent discoverableIntent = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            discoverableIntent.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, duration);
            requestBtDiscoveryResultLauncher.launch(discoverableIntent);
            askingDiscoverable = true;
        } catch (SecurityException ex) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                missingPermission(getApplicationContext(), Manifest.permission.BLUETOOTH_ADVERTISE);
                log(TAG, "Missing permission", ex);
            }
        }
    }

    public void sync() {
        startHidDeviceDiscovery();
    }

    public void showAmiiboPicker() {
        if (Objects.nonNull(controllerFragment)) {
            runOnUiThread(() -> controllerFragment.showAmiiboPicker());
        }
    }

    public void setPlayerLights(LedState led1, LedState led2, LedState led3, LedState led4) {
        controllerFragment.setPlayerLights(led1, led2, led3, led4);
    }

    public void rumble(int androidAmplitude) {
        if (Objects.nonNull(controllerFragment)) {
            controllerFragment.rumble(androidAmplitude);
        }
    }


    private class BluetoothBroadcastReceiverListener
            extends BluetoothBroadcastReceiver.BbrListener {

        @Override
        public void stateChangedTo(int state) {
            switch (state) {
                case STATE_TURNING_ON:
                    log(TAG, "Bluetooth turning on");
                    break;
                case STATE_ON:
                    log(TAG, "Bluetooth on");
                    setupHidService();
                    break;
                case STATE_TURNING_OFF:
                    log(TAG, "Bluetooth turning off");
                    break;
                case STATE_OFF:
                    log(TAG, "Bluetooth off");
                    break;
                default:
            }
        }

        @Override
        public void scanModeChanged(int mode) {
            askingDiscoverable = false;
            if (mode != SCAN_MODE_CONNECTABLE_DISCOVERABLE && bluetoothControllerService != null
                    && !bluetoothControllerService.isConnected()
                    && !bluetoothControllerService.isDualRoleBlocked()) {
                startHidDeviceDiscovery();
            }
        }

        @Override
        public void onBonded(BluetoothDevice device) {
            if (bluetoothControllerService != null && !bluetoothControllerService.isConnected()) {
                bluetoothControllerService.connect(device);
            }
        }
    }

    public void onDeviceNotCompatible() {
        runOnUiThread(() -> new AlertDialog.Builder(ControllerActivity.this)
                .setMessage(R.string.device_is_not_compatible)
                .setPositiveButton(R.string.ok, (dialog, which) -> {
                    //TODO Report phone model
                })
                .show());
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (EventUtils.isGamePadSource(event.getSource())) {
            if (controllerFragment != null && controllerFragment.handleKey(keyCode, event)) {
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (EventUtils.isGamePadSource(event.getSource())) {
            if (controllerFragment != null && controllerFragment.handleKey(keyCode, event)) {
                return true;
            }
        }
        return super.onKeyUp(keyCode, event);
    }


    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (EventUtils.isGamePadSource(event.getSource())) {
            if (controllerFragment != null && controllerFragment.handleGenericMotionEvent(event)) {
                return true;
            }
        }
        return super.onGenericMotionEvent(event);
    }

    private void enableFullscreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            final Window window = getWindow();
            WindowCompat.setDecorFitsSystemWindows(window, false);

            WindowInsetsControllerCompat controller =
                    WindowCompat.getInsetsController(window, window.getDecorView());

            controller.hide(WindowInsetsCompat.Type.statusBars()
                    | WindowInsetsCompat.Type.navigationBars());
            controller.setSystemBarsBehavior(
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            );
        } else {
            enableFullscreenLegacy();
        }
    }

    @SuppressWarnings("deprecation")
    private void enableFullscreenLegacy() {
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
    }
}
