# Switch HID Simulator 0.1 — laboratorio Bluetooth

Non è un emulatore di giochi o del firmware Nintendo. Invia un sottoinsieme
documentato dei comandi del controller Switch, verifica le risposte attese
e controlla i report di input. Non scrive SPI, chiavi o firmware.

## Tablet senza root (prima scelta)

1. Installa sul tablet `build/Switch-HID-Simulator-0.1.apk`.
2. Installa sull'A53 la nuova build di JoyConDroid:
   `../app/build/outputs/apk/debug/app-debug.apk`.
   Lascia attivi Companion e patch v4 dinamica. Chiudi HID Probe.
3. Il descrittore HID di JoyConDroid è diverso da quello di HID Probe:
   se il tablet è ancora associato al telefono dalla prova HID Probe,
   rimuovi SOLO l'associazione A53↔tablet da entrambi, non il DS4.
   Apri JoyConDroid → Pro Controller → DualShock 4 wireless (native HID),
   scegli il DS4 già associato e il layout. Associa il tablet all'A53
   dal menu Bluetooth. Il nome pubblicizzato può essere Pro Controller.
4. Su A53 premi "Switch simulator (test receiver)" e scegli il tablet
   (non il DS4). L'app richiede la connessione HID Device al peer selezionato.
   La scelta è solo per questa sessione, senza MAC hardcoded.
5. Sul tablet apri Switch HID Simulator, seleziona il telefono associato
   e verifica il profilo HID Host: stato 2 = connessione attiva. Premi
   "Invia richiesta singola 0x02" per verificare l'API di output, poi
   "Avvia negoziazione Nintendo" e muovi il controller per 20–30 secondi.
6. Raccogli i log **dall'A53**, non dal tablet:
   ```bash
   adb logcat -d -s JCD-SwitchSim:I > switch-sim-a53.txt
   python3 switch_sim.py --log switch-sim-a53.txt
   ```
   Con entrambi i dispositivi via USB, usa `adb -s SERIAL_A53 ...`.

La sequenza invia 0x02 device info, 0x08 power mode, 0x10 SPI read
(calibrazione, sola lettura), 0x30 player light, 0x40 IMU off, 0x48
vibration enable (rumble neutro) e 0x03 mode 0x30. Non è una cattura
esatta di tutte le versioni del firmware Nintendo. Il verificatore
controlla RX e ACK app-side (0x21), Pro type 03, echo SPI e campioni 0x30.
Il log TX accepted=true significa che Android ha accettato il report,
non che il tablet lo abbia certamente ricevuto.

### Se sendData è bloccata

Android HID Host espone sendData come API non pubblica. Il simulatore
prova a usarla con il normale permesso Bluetooth; Samsung può limitarla.
Prima prova senza modifiche. Se compare NoSuchMethodException / accesso
API nascosta, Android documenta un'impostazione di debug ADB senza root.
Solo **sul tablet**, salva il valore precedente:

```bash
adb shell settings get global hidden_api_policy
adb shell settings put global hidden_api_policy 1
adb shell am force-stop dev.hidbridge.switchsim
```

Riapri l'app. Dopo il test ripristina il valore precedente: se era
`null`, usa `adb shell settings delete global hidden_api_policy`;
altrimenti usa `adb shell settings put global hidden_api_policy VALORE`.
Questa impostazione di sviluppo riguarda tutte le app, quindi non va
lasciata modificata. Non disabilita controlli Bluetooth di permessi
privilegiati Samsung. Se sendData resta bloccata, usa il PC Linux.

## PC Linux (alternativa con risposte effettivamente ricevute)

Serve un adattatore Bluetooth Classic e il normale profilo HID Host
BlueZ attivo. Associa il PC al telefono, scegli il PC come ricevitore test
in JoyConDroid. Identifica il dispositivo Nintendo con:

```bash
ls /dev/hidraw*
for d in /sys/class/hidraw/hidraw*; do echo "$d"; cat "$d/device/uevent"; done
```

Usa SOLO l'hidraw corrispondente al telefono:

```bash
python3 switch_sim.py --hidraw /dev/hidrawN
```

Se non hai permessi per il nodo, usa sudo per questo comando specifico.
Il programma controlla gli ID del descrittore prima di inviare; non
modifica BlueZ. In modalità hidraw verifica gli ACK ricevuti dal PC e
misura gli stati del report full 0x30. Non è stato testato su un adapter
reale in questo ambiente.

## Test offline e build

```bash
bash build.sh
python3 switch_sim.py --self-test
```

Android packet fixtures: compila ed esegui src/Packets.java + src/PacketsTest.java.
Le app sono debug build. I test su hardware e il primo pairing con una Switch
reale rimangono da eseguire. Il tablet non espone i report vendor grezzi al
normale InputDevice; la prova effettiva di ricezione richiede hidraw o HCI.
La patch v4 resta specifica del firmware A53 già testato.

Riferimenti:
- https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/main/android/app/src/com/android/bluetooth/hid/HidHostService.java
- https://developer.android.com/guide/app-compatibility/restrictions-non-sdk-interfaces
- https://github.com/dekuNukem/Nintendo_Switch_Reverse_Engineering/blob/master/bluetooth_hid_notes.md
- https://github.com/dekuNukem/Nintendo_Switch_Reverse_Engineering/blob/master/bluetooth_hid_subcommands_notes.md

## 0.2: receiver and peripheral tests

Install `build/Switch-HID-Simulator-0.2.apk` over the old version.
Use **Modalità input Android 0x3F** to test ordinary gamepad events;
use **Modalità Nintendo 0x30** or the negotiation sequence for Switch
protocol. The latter is vendor-defined and generally not translated into
Android gamepad events. The simulator has additional buttons for IMU enable,
player light 2 and a brief moderate rumble pulse (with explicit stop).
Neither an Android input counter nor TX acceptance proves raw 0x30 receipt.

### Verify incoming HCI traffic on the tablet (no root if Samsung exports it)

Enable full Bluetooth HCI snoop in tablet developer options; toggle only
tablet Bluetooth if needed. Start capture before connecting the A53 so the
connection-complete event identifies its MAC. Select the tablet in
JoyConDroid, negotiate full mode, move the DS4, then make an ADB bugreport
on the tablet:

    adb -s TABLET_SERIAL bugreport tablet-switch.zip
    python3 verify_hci.py tablet-switch.zip --phone-mac A53_BLUETOOTH_MAC

If Samsung includes a full `btsnoop_hci.log`, the parser counts actual
incoming HID 0x30/0x21/0x3f packets for the identified phone connection,
distinct input/IMU states, ACKs and approximate rate. It can also read a
raw btsnoop file. Missing/truncated/filtered captures or captures without
the connection event are inconclusive; use Linux hidraw instead. Disable
snoop after testing; keep the full bugreport private (contains other system
information). Share only the parser's output. Parser fixtures:
`python3 verify_hci.py --self-test`. No physical HCI capture tested yet.
