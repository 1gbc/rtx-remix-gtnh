package com.nvidia.rtxremix.gtnh.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/**
 * Validates that the staged {@code remix-sdk} directory contains a mutually compatible
 * Windows x64 RTX Remix {@code 2555bbc3} runtime and C API {@code 0.19.0} JNI bridge
 * before any native library is loaded.
 */
final class RuntimeCompatibility {
    static final String EXPECTED_RUNTIME_TAG = "2555bbc3";
    static final String EXPECTED_CAPI_VERSION = "0.19.0";
    static final int PE_MACHINE_AMD64 = 0x8664;

    private static final String PRODUCT_PREFIX = "dxvk-remix (";
    private static final int MAX_RSRC_SCAN_BYTES = 2 * 1024 * 1024;
    private static final List<String> REQUIRED_BRIDGE_0190_EXPORTS = List.of(
            "Java_com_nvidia_rtxremix_RemixBridge_initialize",
            "Java_com_nvidia_rtxremix_RemixBridge_setWorldOrigin",
            "Java_com_nvidia_rtxremix_RemixBridge_waterNormalsTextureSize",
            "Java_com_nvidia_rtxremix_RemixBridge_generateWaterNormals",
            "Java_com_nvidia_rtxremix_RemixBridge_processWorkingDirectory",
            "Java_com_nvidia_rtxremix_RemixBridge_setProcessEnvironmentVariable",
            "Java_com_nvidia_rtxremix_RemixBridge_setCrashDirectory"
    );

    record VerifiedRuntime(
            Path runtimeDirectory,
            Path d3d9Dll,
            Path bridgeDll,
            Path usdgDll,
            String d3d9ProductName,
            String d3d9Sha256,
            String bridgeSha256) {}

    private RuntimeCompatibility() {}

    static VerifiedRuntime verifyRuntimeDirectory(Path runtimeDirectory) {
        Path runtime = runtimeDirectory.toAbsolutePath().normalize();
        Path d3d9 = runtime.resolve("d3d9.dll");
        Path bridge = runtime.resolve("remixbridge.dll");
        Path usdg = runtime.resolve("usdg.dll");

        if (!Files.isRegularFile(d3d9) || !Files.isRegularFile(bridge)) {
            throw new IllegalStateException(
                    "Missing d3d9.dll or remixbridge.dll in " + runtime
                            + ". Run tools/Stage-RemixRuntime.ps1 -RuntimeProfile 2555bbc3 for this game directory.");
        }
        if (!Files.isRegularFile(usdg)) {
            throw new IllegalStateException(
                    "Incompatible RTX Remix runtime in " + runtime
                            + ": missing usdg.dll required by minecraft-rtx2-" + EXPECTED_RUNTIME_TAG
                            + "-win64-release (C API " + EXPECTED_CAPI_VERSION
                            + "). An older v0.1.1 (a00da12a / 0.16.1) runtime cannot be mixed with this mod build.");
        }

        try {
            assertPeAmd64(d3d9);
            assertPeAmd64(bridge);
            assertPeAmd64(usdg);

            String productName = readDxvkProductName(d3d9);
            if (productName == null || !productName.contains(EXPECTED_RUNTIME_TAG)) {
                throw new IllegalStateException(
                        "Incompatible d3d9.dll in " + runtime
                                + ": detected '" + (productName == null ? "unknown" : productName)
                                + "', expected runtime tag '" + EXPECTED_RUNTIME_TAG
                                + "' (C API " + EXPECTED_CAPI_VERSION + "). Refusing to load mismatched ABI.");
            }

            assertBridgeExports0190(bridge);

            String d3d9Hash = sha256Hex(d3d9);
            String bridgeHash = sha256Hex(bridge);
            return new VerifiedRuntime(runtime, d3d9, bridge, usdg, productName, d3d9Hash, bridgeHash);
        } catch (IOException error) {
            throw new IllegalStateException("Failed to inspect RTX Remix runtime in " + runtime, error);
        }
    }

    static int readPeMachine(Path file) throws IOException {
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            long size = ch.size();
            if (size < 0x40) {
                throw new IllegalStateException("File is too small to be a PE binary: " + file);
            }
            ByteBuffer dos = ByteBuffer.allocate(0x40).order(ByteOrder.LITTLE_ENDIAN);
            readFully(ch, dos, 0);
            if (dos.get(0) != 'M' || dos.get(1) != 'Z') {
                throw new IllegalStateException("Invalid PE header (missing MZ) in " + file);
            }
            int peOffset = dos.getInt(0x3C);
            if (peOffset < 0 || (long) peOffset + 24 > size) {
                throw new IllegalStateException("Invalid PE offset in " + file);
            }
            ByteBuffer coff = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
            readFully(ch, coff, peOffset);
            if (coff.get(0) != 'P' || coff.get(1) != 'E' || coff.get(2) != 0 || coff.get(3) != 0) {
                throw new IllegalStateException("Invalid PE signature in " + file);
            }
            return Short.toUnsignedInt(coff.getShort(4));
        }
    }

    private static void assertPeAmd64(Path file) throws IOException {
        int machine = readPeMachine(file);
        if (machine != PE_MACHINE_AMD64) {
            throw new IllegalStateException(String.format(
                    "Unsupported PE architecture in %s: expected Windows x64 (0x%04X), got 0x%04X",
                    file, PE_MACHINE_AMD64, machine));
        }
    }

    /**
     * Reads the UTF-16LE {@code ProductName} string beginning with {@code dxvk-remix (} from
     * the PE {@code .rsrc} section (avoiding reading the entire multi-hundred-MB DLL).
     */
    static String readDxvkProductName(Path file) throws IOException {
        try (FileChannel ch = FileChannel.open(file, StandardOpenOption.READ)) {
            long fileSize = ch.size();
            ByteBuffer dos = ByteBuffer.allocate(0x40).order(ByteOrder.LITTLE_ENDIAN);
            readFully(ch, dos, 0);
            int peOffset = dos.getInt(0x3C);
            ByteBuffer coff = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
            readFully(ch, coff, peOffset);
            int sectionCount = Short.toUnsignedInt(coff.getShort(6));
            int optionalHeaderSize = Short.toUnsignedInt(coff.getShort(20));
            long sectionTableOffset = (long) peOffset + 24L + optionalHeaderSize;

            ByteBuffer secBuf = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < sectionCount; i++) {
                long off = sectionTableOffset + (long) i * 40L;
                if (off + 40L > fileSize) break;
                secBuf.clear();
                readFully(ch, secBuf, off);
                String name = readSectionName(secBuf);
                if (".rsrc".equals(name)) {
                    int rawSize = secBuf.getInt(16);
                    int rawPtr = secBuf.getInt(20);
                    if (rawPtr <= 0 || rawSize <= 0 || (long) rawPtr >= fileSize) continue;
                    int toRead = (int) Math.min(Math.min((long) rawSize, fileSize - rawPtr), MAX_RSRC_SCAN_BYTES);
                    ByteBuffer rsrc = ByteBuffer.allocate(toRead);
                    readFully(ch, rsrc, rawPtr);
                    String found = extractUtf16ProductTag(rsrc.array());
                    if (found != null) return found;
                }
            }
            // Fallback for small synthetic test PE files without a .rsrc section
            if (fileSize <= MAX_RSRC_SCAN_BYTES) {
                ByteBuffer all = ByteBuffer.allocate((int) fileSize);
                readFully(ch, all, 0);
                return extractUtf16ProductTag(all.array());
            }
            return null;
        }
    }

    private static String readSectionName(ByteBuffer secBuf) {
        int len = 0;
        while (len < 8 && secBuf.get(len) != 0) len++;
        return new String(secBuf.array(), 0, len, StandardCharsets.US_ASCII);
    }

    private static String extractUtf16ProductTag(byte[] bytes) {
        byte[] needle = PRODUCT_PREFIX.getBytes(StandardCharsets.UTF_16LE);
        int pos = indexOf(bytes, needle);
        if (pos < 0) return null;
        int end = pos;
        int limit = Math.min(bytes.length - 1, pos + 256);
        while (end + 1 < limit) {
            if (bytes[end] == 0 && bytes[end + 1] == 0) break;
            end += 2;
        }
        return new String(bytes, pos, end - pos, StandardCharsets.UTF_16LE);
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static void assertBridgeExports0190(Path bridgeDll) throws IOException {
        byte[] bytes = Files.readAllBytes(bridgeDll);
        String ascii = new String(bytes, StandardCharsets.ISO_8859_1);
        for (String symbol : REQUIRED_BRIDGE_0190_EXPORTS) {
            if (!ascii.contains(symbol)) {
                throw new IllegalStateException(
                        "Incompatible remixbridge.dll at " + bridgeDll
                                + ": missing C API " + EXPECTED_CAPI_VERSION + " JNI export '" + symbol
                                + "'. Refusing to load an outdated 0.16.1 bridge against 0.19.0 bindings.");
            }
        }
    }

    static String sha256Hex(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        byte[] buffer = new byte[65536];
        try (InputStream in = Files.newInputStream(file)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        byte[] hash = digest.digest();
        StringBuilder sb = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            sb.append(Character.forDigit((b >>> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString().toUpperCase();
    }

    private static void readFully(FileChannel ch, ByteBuffer dst, long position) throws IOException {
        long pos = position;
        while (dst.hasRemaining()) {
            int n = ch.read(dst, pos);
            if (n < 0) throw new IOException("Unexpected EOF while reading PE file");
            pos += n;
        }
        dst.flip();
    }
}
