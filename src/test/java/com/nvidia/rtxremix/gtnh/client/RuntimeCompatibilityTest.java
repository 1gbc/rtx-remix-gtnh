package com.nvidia.rtxremix.gtnh.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeCompatibilityTest {

    private static final String BRIDGE_0190_EXPORTS = String.join("\0",
            "Java_com_nvidia_rtxremix_RemixBridge_initialize",
            "Java_com_nvidia_rtxremix_RemixBridge_setWorldOrigin",
            "Java_com_nvidia_rtxremix_RemixBridge_waterNormalsTextureSize",
            "Java_com_nvidia_rtxremix_RemixBridge_generateWaterNormals",
            "Java_com_nvidia_rtxremix_RemixBridge_processWorkingDirectory",
            "Java_com_nvidia_rtxremix_RemixBridge_setProcessEnvironmentVariable",
            "Java_com_nvidia_rtxremix_RemixBridge_setCrashDirectory");

    private static final String BRIDGE_0161_EXPORTS = String.join("\0",
            "Java_com_nvidia_rtxremix_RemixBridge_initialize",
            "Java_com_nvidia_rtxremix_RemixBridge_dxvkGetInteropInfo");

    private static byte[] syntheticPe(int machine, byte[] trailingPayload) {
        int peOffset = 0x80;
        int headerSize = peOffset + 24;
        ByteBuffer buf = ByteBuffer.allocate(headerSize + trailingPayload.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.put(0, (byte) 'M');
        buf.put(1, (byte) 'Z');
        buf.putInt(0x3C, peOffset);
        buf.put(peOffset, (byte) 'P');
        buf.put(peOffset + 1, (byte) 'E');
        buf.putShort(peOffset + 4, (short) machine);
        buf.putShort(peOffset + 6, (short) 0); // 0 sections => small-file scan fallback
        buf.putShort(peOffset + 20, (short) 0);
        buf.position(headerSize);
        buf.put(trailingPayload);
        return buf.array();
    }

    private static byte[] utf16Z(String s) {
        return (s + "\0").getBytes(StandardCharsets.UTF_16LE);
    }

    @Test
    void acceptsMatching2555bbc3RuntimeAnd0190Bridge(@TempDir Path dir) throws IOException {
        Files.write(dir.resolve("d3d9.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, utf16Z("dxvk-remix (remix-main+2555bbc3)")));
        Files.write(dir.resolve("usdg.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, new byte[16]));
        Files.write(dir.resolve("remixbridge.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, BRIDGE_0190_EXPORTS.getBytes(StandardCharsets.US_ASCII)));

        var verified = RuntimeCompatibility.verifyRuntimeDirectory(dir);
        assertEquals("dxvk-remix (remix-main+2555bbc3)", verified.d3d9ProductName());
        assertEquals(64, verified.d3d9Sha256().length());
        assertEquals(64, verified.bridgeSha256().length());
    }

    @Test
    void rejectsLegacyA00da12aRuntimeMissingUsdg(@TempDir Path dir) throws IOException {
        Files.write(dir.resolve("d3d9.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, utf16Z("dxvk-remix (remix-main+a00da12a)")));
        Files.write(dir.resolve("remixbridge.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, BRIDGE_0190_EXPORTS.getBytes(StandardCharsets.US_ASCII)));

        var ex = assertThrows(IllegalStateException.class, () -> RuntimeCompatibility.verifyRuntimeDirectory(dir));
        assertTrue(ex.getMessage().contains("usdg.dll"));
    }

    @Test
    void rejectsMismatchedA00da12aD3d9EvenIfUsdgPresent(@TempDir Path dir) throws IOException {
        Files.write(dir.resolve("d3d9.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, utf16Z("dxvk-remix (remix-main+a00da12a)")));
        Files.write(dir.resolve("usdg.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, new byte[16]));
        Files.write(dir.resolve("remixbridge.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, BRIDGE_0190_EXPORTS.getBytes(StandardCharsets.US_ASCII)));

        var ex = assertThrows(IllegalStateException.class, () -> RuntimeCompatibility.verifyRuntimeDirectory(dir));
        assertTrue(ex.getMessage().contains("a00da12a"));
        assertTrue(ex.getMessage().contains("2555bbc3"));
    }

    @Test
    void rejectsLegacy0161BridgeMixedWith2555bbc3Runtime(@TempDir Path dir) throws IOException {
        Files.write(dir.resolve("d3d9.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, utf16Z("dxvk-remix (remix-main+2555bbc3)")));
        Files.write(dir.resolve("usdg.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, new byte[16]));
        Files.write(dir.resolve("remixbridge.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, BRIDGE_0161_EXPORTS.getBytes(StandardCharsets.US_ASCII)));

        var ex = assertThrows(IllegalStateException.class, () -> RuntimeCompatibility.verifyRuntimeDirectory(dir));
        assertTrue(ex.getMessage().contains("0.19.0"));
    }

    @Test
    void rejectsWrongArchitectureBinaries(@TempDir Path dir) throws IOException {
        // ARM64 machine = 0xAA64
        Files.write(dir.resolve("d3d9.dll"),
                syntheticPe(0xAA64, utf16Z("dxvk-remix (remix-main+2555bbc3)")));
        Files.write(dir.resolve("usdg.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, new byte[16]));
        Files.write(dir.resolve("remixbridge.dll"),
                syntheticPe(RuntimeCompatibility.PE_MACHINE_AMD64, BRIDGE_0190_EXPORTS.getBytes(StandardCharsets.US_ASCII)));

        var ex = assertThrows(IllegalStateException.class, () -> RuntimeCompatibility.verifyRuntimeDirectory(dir));
        assertTrue(ex.getMessage().contains("0xAA64"));
    }

    @Test
    void rejectsCorruptedNonPeFiles(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("d3d9.dll"), "not a dll");
        Files.writeString(dir.resolve("usdg.dll"), "not a dll");
        Files.writeString(dir.resolve("remixbridge.dll"), "not a dll");

        assertThrows(IllegalStateException.class, () -> RuntimeCompatibility.verifyRuntimeDirectory(dir));
    }
}
