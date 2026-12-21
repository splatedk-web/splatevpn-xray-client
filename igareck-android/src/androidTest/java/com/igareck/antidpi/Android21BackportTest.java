package com.igareck.antidpi;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;
import android.os.Looper;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import static org.junit.Assert.*;

public class Android21BackportTest {
    private final Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();

    @Test public void occupiedPortIsReportedAndReusableAfterClose() throws Exception {
        int port;
        try (ServerSocket listener = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = listener.getLocalPort();
            try {
                SplatePortCheck.requireFree(port);
                fail("busy port accepted");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("127.0.0.1:" + port));
            }
        }
        SplatePortCheck.requireFree(port);
    }

    @Test public void ethernetNameGuardTracksAndroidVersion() {
        assertTrue(PlainAdbActivator.possibleConflict("eth0", 30));
        assertFalse(PlainAdbActivator.possibleConflict("usb0", 34));
        assertTrue(PlainAdbActivator.possibleConflict("usb1", 35));
        assertFalse(PlainAdbActivator.possibleConflict("wlan0", 35));
    }

    @Test public void missingVisibilitySetterIsToleratedOnlyOnLegacyAndroid() throws Exception {
        Context firmware = new ContextWrapper(app) {
            @Override public Object getSystemService(String service) {
                if (!"ethernet".equals(service)) return super.getSystemService(service);
                if (Build.VERSION.SDK_INT < 30) assertSame(Looper.getMainLooper(), Looper.myLooper());
                return new Object();
            }
        };
        try {
            assertFalse(new PacketRecovery.AndroidHost(firmware).restoreVisibility());
            assertTrue(Build.VERSION.SDK_INT < 30);
        } catch (NoSuchMethodException expected) {
            assertTrue(Build.VERSION.SDK_INT >= 30);
        }
    }

    private static class Host implements PacketRecovery.Host {
        int pid = 123;
        int restores;
        boolean tapPresent;
        public int pid() { return pid; }
        public String startTicks(int p) { return "456"; }
        public List<Integer> nativePids(String instance) { return Collections.emptyList(); }
        public List<String> interfaces() { return Collections.singletonList(tapPresent ? "testtap0" : "eth0"); }
        public boolean restoreVisibility() { restores++; return false; }
    }

    @Test public void recoveryRequiresReleasedOwnerAndIgnoresUnrelatedEthernet() throws Exception {
        File root = Files.createTempDirectory(app.getCacheDir().toPath(), "journal").toFile().getCanonicalFile();
        Host host = new Host();
        String epoch = UUID.randomUUID().toString();
        String instance = UUID.randomUUID().toString();
        try (PacketRecovery recovery = new PacketRecovery(root, 12345, epoch, host)) {
            File dir = recovery.begin(instance);
            recovery.checkpoint(dir, "testtap0", true);
            host.pid++;
            try {
                recovery.sweep(instance, epoch);
                fail("removed a live owner's journal");
            } catch (IOException expected) {
                assertTrue(dir.exists());
                assertEquals(0, host.restores);
            }
            host.pid--;
            host.tapPresent = true;
            try {
                recovery.sweep(instance, epoch);
                fail("removed a journal with a live TAP");
            } catch (IOException expected) {
                assertTrue(dir.exists());
                assertEquals(0, host.restores);
            }
            host.tapPresent = false;
            assertFalse(recovery.sweep(instance, epoch).getBoolean("visibility_restored"));
            assertEquals(1, host.restores);
            assertFalse(dir.exists());
        } finally {
            new File(root, "igareck-antidpi-12345.lock").delete();
            root.delete();
        }
    }
}
