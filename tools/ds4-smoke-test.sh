#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
jar="${ANDROID_JAR:-${ANDROID_HOME:-/opt/android-sdk}/platforms/android-36/android.jar}"
mkdir -p "$tmp/org/junit"
# Minimal assertion shim for the same JUnit fixtures when Gradle dependencies are unavailable.
cat > "$tmp/org/junit/Test.java" <<'JAVA'
package org.junit; public @interface Test {}
JAVA
cat > "$tmp/org/junit/Assert.java" <<'JAVA'
package org.junit;
public class Assert {
 public static void assertEquals(long a,long b){if(a!=b)throw new AssertionError(a+" != "+b);}
 public static void assertEquals(Object a,Object b){if(!java.util.Objects.equals(a,b))throw new AssertionError(a+" != "+b);}
 public static void assertTrue(boolean a){if(!a)throw new AssertionError("not true");}
 public static void assertFalse(boolean a){if(a)throw new AssertionError("not false");}
 public static void assertNotNull(Object a){if(a==null)throw new AssertionError("null");}
 public static void assertNull(Object a){if(a!=null)throw new AssertionError("not null");}
 public static void assertArrayEquals(byte[] a,byte[] b){if(!java.util.Arrays.equals(a,b))throw new AssertionError("arrays differ");}
}
JAVA
cat > "$tmp/Run.java" <<'JAVA'
public class Run {public static void main(String[] args) throws Exception {
 var t=new com.rdapps.gamepad.ds4.Ds4ReportTest();
 t.packetFixtures();t.feedbackFixtures();
 new com.rdapps.gamepad.ds4.NativeDs4StateTest().keysAxesAndRelease();
 System.out.println("DS4 raw and native state fixtures passed; transport compiles (no on-device test).");
 new com.rdapps.gamepad.ds4.DualRoleGuardTest().registrationDropsConnectedController();
 new com.rdapps.gamepad.ds4.DualRoleGuardTest().laterDisconnectIsNotBlamedOnRegistration();
 new com.rdapps.gamepad.ds4.DualRoleGuardTest().repeatedLinksThatNeverReachHidHost();
 new com.rdapps.gamepad.ds4.DualRoleGuardTest().workingControllerResetsTheCount();
 new com.rdapps.gamepad.ds4.DualRoleGuardTest().linksOutsideRegistrationAreIgnored();
 new com.rdapps.gamepad.ds4.DualRoleGuardTest().longLinksAreRealUseEvenWithoutHostEvents();
 new com.rdapps.gamepad.ds4.DualRolePatchTest().recognisesOnlyExactInstructions();
 new com.rdapps.gamepad.ds4.DualRolePatchTest().missingOrShortFileIsUnknown();
 new com.rdapps.gamepad.ds4.DualRoleRepairTest().reportsOnlyTheFinalReason();
 new com.rdapps.gamepad.ds4.DualRoleRepairTest().explainsMissingRootModuleAndTimeout();
 System.out.println("Dual-role loss detection and overlay probe fixtures passed.");
 var evdev=new com.rdapps.gamepad.ds4.EvdevDs4StateTest();
 evdev.kernelDriverLayout();evdev.genericHidLayout();evdev.hatAndPacketEnd();
 evdev.lostEventsReleaseEverything();evdev.capabilityBitmap();
 var root=new com.rdapps.gamepad.ds4.Ds4RootClientTest();
 root.readsMessagesAfterOtherOutput();root.explainsWhyTheReaderDidNotStart();
 root.closingEndsTheReader();root.commandAcceptsOnlyAnAddress();
 System.out.println("Background input decoding and root reader protocol fixtures passed.");
}}
JAVA
javac --release 21 -cp "$jar" -d "$tmp" "$tmp"/org/junit/*.java "$tmp/Run.java" \
 app/src/main/java/com/rdapps/gamepad/ds4/{Ds4Report,Ds4Session,NativeDs4State,NativeDs4Input,NativeDs4Peripherals,NativeDs4Reconnect,GyroBiasCalibration,DualRoleGuard,DualRolePatch,DualRoleRepair,Ds4Feedback,EvdevDs4State,Ds4RootProtocol,Ds4RootReader,Ds4RootClient,Ds4BackgroundInput}.java \
 app/src/test/java/com/rdapps/gamepad/ds4/{Ds4ReportTest,NativeDs4StateTest,DualRoleGuardTest,DualRolePatchTest,DualRoleRepairTest,EvdevDs4StateTest,Ds4RootClientTest}.java
java -cp "$tmp" Run

# After an app build, exercise the actual existing Nintendo encoder too, not
# a second implementation of its bit/axis packing. No Android runtime or Switch.
classes=app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes
rjar=app/build/intermediates/compile_and_runtime_r_class_jar/debug/processDebugResources/R.jar
if [[ -f "$classes/com/rdapps/gamepad/ds4/Ds4NintendoMapping.class" && -f "$rjar" ]]; then
 cat > "$tmp/NintendoRun.java" <<'JAVA'
public class NintendoRun {public static void main(String[] args) {
 new com.rdapps.gamepad.ds4.NintendoBridgeReportTest().nintendoWireLayout();
 System.out.println("Nintendo 0x30 button/stick encoding and report length fixtures passed.");
}}
JAVA
 javac --release 21 -cp "$tmp:$classes:$jar:$rjar" -d "$tmp" "$tmp/NintendoRun.java" \
   app/src/test/java/com/rdapps/gamepad/ds4/NintendoBridgeReportTest.java
 java -cp "$tmp:$classes:$jar:$rjar" NintendoRun
else
 echo "Nintendo encoder fixture skipped: build app first."
fi
