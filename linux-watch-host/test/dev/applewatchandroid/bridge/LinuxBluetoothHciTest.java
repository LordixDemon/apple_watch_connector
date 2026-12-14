package dev.applewatchandroid.bridge;

import java.io.ByteArrayInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static dev.applewatchandroid.bridge.DesktopTestSupport.*;

/** Standalone regressions for Linux Bluetooth controller cleanup and HCI broker diagnostics. */
public final class LinuxBluetoothHciTest {
    public static void main(String[] args) throws Exception {
        testAdapterAddressVerificationAndChildCleanup();
        testBrokerDiagnosticsAndLineReading();
        System.out.println("Linux Bluetooth HCI: PASS");
    }

    private static void testAdapterAddressVerificationAndChildCleanup() throws Exception {
        LinuxBluetoothController.verifyAdapterAddress("aa:bb:cc:dd:ee:01", "s \"AA:BB:CC:DD:EE:01\"\n");
        for (String report : new String[]{"s \"AA:BB:CC:DD:EE:02\"", "", "s \"AA:BB:CC:DD:EE:01\" trailing"}) {
            assertThrows(
                    IOException.class,
                    () -> LinuxBluetoothController.verifyAdapterAddress("aa:bb:cc:dd:ee:01", report),
                    "Wrong/stale adapter was accepted");
        }
        Process child = new ProcessBuilder("/bin/sleep", "30").start();
        LinuxBluetoothController controller = new LinuxBluetoothController(Path.of("unused"));
        try {
            // Inject only the owned OS resources; this test never opens Bluetooth.
            var processField = LinuxBluetoothController.class.getDeclaredField("process");
            processField.setAccessible(true);
            processField.set(controller, child);
            var outputField = LinuxBluetoothController.class.getDeclaredField("output");
            outputField.setAccessible(true);
            outputField.set(controller, new DataOutputStream(new OutputStream() {
                @Override
                public void write(int value) {}

                @Override
                public void close() throws IOException {
                    throw new IOException("Synthetic pipe failure");
                }
            }));
            assertThrows(IOException.class, controller::close, "Expected close() to propagate pipe failure");
            assertFalse(child.isAlive(), "Pipe failure left a broker alive");
            controller.close();
        } finally {
            child.destroyForcibly();
            child.waitFor();
        }
    }

    private static void testBrokerDiagnosticsAndLineReading() throws Exception {
        for (String line : new String[]{
                "HCI_BROKER_V1:TX ACL cid=0x0006 pb=0 opcode=0x01 bytes=16 elapsedMs=120",
                "HCI_BROKER_V1:RX ACL cid=0x0006 pb=2 opcode=none bytes=9 elapsedMs=121",
                "HCI_BROKER_V1:RX EVENT code=0x13 bytes=8 elapsedMs=122",
                "HCI_BROKER_V1:TX COMMAND opcode=0x2019 bytes=32 elapsedMs=123"}) {
            assertEquals("LINUX " + line, LinuxBluetoothController.brokerDiagnostic(line),
                    "Invalid broker metadata relay");
        }
        for (String line : new String[]{
                "", "native crash /private/path", "HCI_BROKER_V1:TX raw=010203",
                "HCI_BROKER_V1:TX ACL cid=0x0006 pb=0 opcode=0x01 bytes=16 elapsedMs=120 key=deadbeef",
                "HCI_BROKER_V1:RX EVENT code=0x13 bytes=8 elapsedMs=122\nsecret",
                "x".repeat(1024)}) {
            assertNull(LinuxBluetoothController.brokerDiagnostic(line), "Invalid broker metadata relay");
        }
        String valid = "HCI_BROKER_V1:RX EVENT code=0x08 bytes=7 elapsedMs=124";
        ByteArrayInputStream input = new ByteArrayInputStream(
                ("x".repeat(4096) + "\n" + valid + "\n" + "truncated").getBytes(StandardCharsets.UTF_8));
        assertEquals("", LinuxBluetoothController.readBrokerLine(input), "Invalid broker metadata relay");
        assertEquals(valid, LinuxBluetoothController.readBrokerLine(input), "Invalid broker metadata relay");
        assertNull(LinuxBluetoothController.readBrokerLine(input), "Invalid broker metadata relay");
    }
}
