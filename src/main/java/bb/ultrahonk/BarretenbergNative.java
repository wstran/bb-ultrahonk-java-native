package bb.ultrahonk;

import org.msgpack.core.MessageBufferPacker;
import org.msgpack.core.MessagePack;
import org.msgpack.core.MessageUnpacker;
import org.msgpack.value.Value;
import org.msgpack.value.ValueFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Native Barretenberg runtime.
 *
 * <p>Talks to the Barretenberg cryptography library through a small JNI shim
 * that statically links {@code libbb-external.a}. All proving system
 * operations go through the single {@code bbapi()} entry point using the
 * MessagePack RPC protocol that Barretenberg defines for its host bindings.
 *
 * <p>The native shared library is bundled inside this JAR for every supported
 * platform under {@code /native/&lt;platform&gt;/libbb_jni.&lt;ext&gt;}. At first
 * use, the runtime extracts the matching library to a temporary file and
 * loads it via {@link System#load(String)}.
 *
 * <p><b>Thread safety:</b> the native runtime holds global state inside the
 * shared library (SRS, allocator, RNG). Calls into {@code bbapi} are not
 * thread-safe — serialize them externally if you need concurrent proving.
 */
public final class BarretenbergNative implements AutoCloseable {

    private static final Object NATIVE_LIB_LOCK = new Object();

    private static volatile boolean nativeLibLoaded = false;

    private BarretenbergNative() {
    }

    /**
     * Initialize the native runtime by loading the bundled JNI shared library.
     * Subsequent calls are no-ops.
     *
     * @return a runtime handle
     * @throws IOException if the bundled library cannot be extracted or loaded
     */
    public static BarretenbergNative create() throws IOException {
        loadNativeLibrary();

        return new BarretenbergNative();
    }

    /**
     * Initialize the BN254 SRS.
     *
     * @param g1Points raw G1 points data (64 bytes per point)
     * @param numPoints number of G1 points (must be positive)
     * @param g2Point raw G2 point data (128 bytes)
     */
    public void initSrs(byte[] g1Points, int numPoints, byte[] g2Point) throws IOException {
        Objects.requireNonNull(g1Points, "g1Points");

        Objects.requireNonNull(g2Point, "g2Point");

        if (numPoints <= 0) {
            throw new IllegalArgumentException("numPoints must be positive: " + numPoints);
        }

        byte[] cmd = packCommand("SrsInitSrs", Map.of(
            "points_buf", ValueFactory.newBinary(g1Points),
            "num_points", ValueFactory.newInteger(numPoints),
            "g2_point", ValueFactory.newBinary(g2Point)
        ));

        byte[] resp = nativeBbapi(cmd);

        checkResponse(resp, "SrsInitSrsResponse");
    }

    /**
     * Initialize the BN254 SRS from local CRS data files.
     *
     * @param g1Path path to {@code bn254_g1.dat}
     * @param g2Path path to {@code bn254_g2.dat}
     * @param numPoints number of G1 points to load (must be positive)
     */
    public void initSrsFromFiles(Path g1Path, Path g2Path, int numPoints) throws IOException {
        if (numPoints <= 0) {
            throw new IllegalArgumentException("numPoints must be positive: " + numPoints);
        }

        byte[] g1;

        try (InputStream is = Files.newInputStream(g1Path)) {
            g1 = is.readNBytes(numPoints * 64);
        }

        initSrs(g1, numPoints, Files.readAllBytes(g2Path));
    }

    /**
     * Prove a circuit.
     *
     * @param acirBytecode raw decompressed ACIR bytecode
     * @param witness raw decompressed witness bytes
     * @param oracleHash {@code "poseidon2"} or {@code "keccak"}
     * @return result map with {@code "proof"}, {@code "public_inputs"}, {@code "vk"}
     */
    public Map<String, Object> circuitProve(byte[] acirBytecode, byte[] witness, String oracleHash) throws IOException {
        Objects.requireNonNull(acirBytecode, "acirBytecode");

        Objects.requireNonNull(witness, "witness");

        Map<String, Value> circuit = new HashMap<>();

        circuit.put("name", ValueFactory.newString("circuit"));

        circuit.put("bytecode", ValueFactory.newBinary(acirBytecode));

        circuit.put("verification_key", ValueFactory.newBinary(new byte[0]));

        Map<String, Value> cmd = new HashMap<>();

        cmd.put("circuit", ValueFactory.newMap(toValueMap(circuit)));

        cmd.put("witness", ValueFactory.newBinary(witness));

        cmd.put("settings", packSettings(oracleHash));

        byte[] resp = nativeBbapi(packCommand("CircuitProve", cmd));

        return parseResponse(resp, "CircuitProveResponse");
    }

    /**
     * Verify a proof.
     *
     * @param vk verification key bytes
     * @param publicInputs public inputs (array of 32-byte field elements)
     * @param proof proof (array of 32-byte field elements)
     * @param oracleHash {@code "poseidon2"} or {@code "keccak"}
     * @return {@code true} if the proof is valid
     */
    public boolean circuitVerify(byte[] vk, byte[][] publicInputs, byte[][] proof, String oracleHash) throws IOException {
        Objects.requireNonNull(vk, "vk");

        Objects.requireNonNull(publicInputs, "publicInputs");

        Objects.requireNonNull(proof, "proof");

        Value[] pubArr = new Value[publicInputs.length];

        for (int i = 0; i < publicInputs.length; i++) {
            pubArr[i] = ValueFactory.newBinary(publicInputs[i]);
        }

        Value[] proofArr = new Value[proof.length];

        for (int i = 0; i < proof.length; i++) {
            proofArr[i] = ValueFactory.newBinary(proof[i]);
        }

        Map<String, Value> cmd = new HashMap<>();

        cmd.put("verification_key", ValueFactory.newBinary(vk));

        cmd.put("public_inputs", ValueFactory.newArray(pubArr));

        cmd.put("proof", ValueFactory.newArray(proofArr));

        cmd.put("settings", packSettings(oracleHash));

        byte[] resp = nativeBbapi(packCommand("CircuitVerify", cmd));

        Map<String, Object> result = parseResponse(resp, "CircuitVerifyResponse");

        Object verified = result.get("verified");

        return verified instanceof Boolean && (Boolean) verified;
    }

    /**
     * Compute the verification key for a circuit.
     *
     * @param acirBytecode raw decompressed ACIR bytecode
     * @param oracleHash {@code "poseidon2"} or {@code "keccak"}
     * @return result map with VK data
     */
    public Map<String, Object> circuitComputeVk(byte[] acirBytecode, String oracleHash) throws IOException {
        Objects.requireNonNull(acirBytecode, "acirBytecode");

        Map<String, Value> circuit = new HashMap<>();

        circuit.put("name", ValueFactory.newString("circuit"));

        circuit.put("bytecode", ValueFactory.newBinary(acirBytecode));

        circuit.put("verification_key", ValueFactory.newBinary(new byte[0]));

        Map<String, Value> cmd = new HashMap<>();

        cmd.put("circuit", ValueFactory.newMap(toValueMap(circuit)));

        cmd.put("settings", packSettings(oracleHash));

        byte[] resp = nativeBbapi(packCommand("CircuitComputeVk", cmd));

        return parseResponse(resp, "CircuitComputeVkResponse");
    }

    /** Allocate memory in the native heap. */
    public long bbmalloc(long size) {
        return nativeBbmalloc(size);
    }

    /** Free memory in the native heap. */
    public void bbfree(long ptr) {
        nativeBbfree(ptr);
    }

    @Override
    public void close() {
    }

    // -------------------- native methods --------------------

    private static native byte[] nativeBbapi(byte[] msgpackInput);

    private static native long nativeBbmalloc(long size);

    private static native void nativeBbfree(long ptr);

    // -------------------- helpers --------------------

    private static void loadNativeLibrary() throws IOException {
        if (nativeLibLoaded) {
            return;
        }

        synchronized (NATIVE_LIB_LOCK) {
            if (nativeLibLoaded) {
                return;
            }

            String resource = resolveNativeLibraryResource();

            try (InputStream is = BarretenbergNative.class.getResourceAsStream(resource)) {
                if (is == null) {
                    throw new IOException("Bundled native library not found on classpath: " + resource
                        + " (this build does not support the current OS/architecture)");
                }

                Path tempLib = Files.createTempFile("libbb_jni-", suffixForCurrentOs());

                tempLib.toFile().deleteOnExit();

                Files.copy(is, tempLib, StandardCopyOption.REPLACE_EXISTING);

                System.load(tempLib.toAbsolutePath().toString());

                nativeLibLoaded = true;
            }
        }
    }

    private static String resolveNativeLibraryResource() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);

        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);

        String platform;

        String libName;

        if (os.contains("mac") || os.contains("darwin")) {
            platform = arch.contains("aarch64") || arch.contains("arm") ? "macos-arm64" : "macos-x86_64";

            libName = "libbb_jni.dylib";
        } else if (os.contains("linux")) {
            platform = arch.contains("aarch64") || arch.contains("arm") ? "linux-arm64" : "linux-x86_64";

            libName = "libbb_jni.so";
        } else if (os.contains("windows")) {
            platform = "windows-x86_64";

            libName = "bb_jni.dll";
        } else {
            throw new UnsupportedOperationException("Unsupported OS: " + os);
        }

        return "/native/" + platform + "/" + libName;
    }

    private static String suffixForCurrentOs() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);

        if (os.contains("mac") || os.contains("darwin")) {
            return ".dylib";
        }

        if (os.contains("windows")) {
            return ".dll";
        }

        return ".so";
    }

    private Value packSettings(String oracleHash) {
        Objects.requireNonNull(oracleHash, "oracleHash");

        Map<String, Value> settings = new HashMap<>();

        settings.put("ipa_accumulation", ValueFactory.newBoolean(false));

        settings.put("oracle_hash_type", ValueFactory.newString(oracleHash));

        settings.put("disable_zk", ValueFactory.newBoolean(false));

        settings.put("optimized_solidity_verifier", ValueFactory.newBoolean(false));

        return ValueFactory.newMap(toValueMap(settings));
    }

    private byte[] packCommand(String commandName, Map<String, Value> fields) throws IOException {
        try (MessageBufferPacker packer = MessagePack.newDefaultBufferPacker()) {
            packer.packArrayHeader(1);

            packer.packArrayHeader(2);

            packer.packString(commandName);

            packer.packMapHeader(fields.size());

            for (Map.Entry<String, Value> entry : fields.entrySet()) {
                packer.packString(entry.getKey());

                packer.packValue(entry.getValue());
            }

            return packer.toByteArray();
        }
    }

    private void checkResponse(byte[] resp, String expectedVariant) throws IOException {
        try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(resp)) {
            unpacker.unpackArrayHeader();

            String variant = unpacker.unpackString();

            if ("ErrorResponse".equals(variant)) {
                Value errorVal = unpacker.unpackValue();

                throw new IOException("bb error: " + errorVal.toJson());
            }

            if (!expectedVariant.equals(variant)) {
                throw new IOException("Expected " + expectedVariant + " but got " + variant);
            }
        }
    }

    private Map<String, Object> parseResponse(byte[] resp, String expectedVariant) throws IOException {
        try (MessageUnpacker unpacker = MessagePack.newDefaultUnpacker(resp)) {
            unpacker.unpackArrayHeader();

            String variant = unpacker.unpackString();

            if ("ErrorResponse".equals(variant)) {
                Value errorVal = unpacker.unpackValue();

                throw new IOException("bb error: " + errorVal.toJson());
            }

            if (!expectedVariant.equals(variant)) {
                throw new IOException("Expected " + expectedVariant + " but got " + variant);
            }

            return valueToMap(unpacker.unpackValue());
        }
    }

    private static Map<String, Object> valueToMap(Value v) {
        Map<String, Object> result = new HashMap<>();

        if (v.isMapValue()) {
            for (Map.Entry<Value, Value> entry : v.asMapValue().entrySet()) {
                String key = entry.getKey().asStringValue().asString();

                Value val = entry.getValue();

                if (val.isBinaryValue()) {
                    result.put(key, val.asBinaryValue().asByteArray());
                } else if (val.isBooleanValue()) {
                    result.put(key, val.asBooleanValue().getBoolean());
                } else if (val.isIntegerValue()) {
                    result.put(key, val.asIntegerValue().toLong());
                } else if (val.isStringValue()) {
                    result.put(key, val.asStringValue().asString());
                } else if (val.isArrayValue()) {
                    List<Value> arr = val.asArrayValue().list();

                    byte[][] byteArrays = new byte[arr.size()][];

                    for (int i = 0; i < arr.size(); i++) {
                        byteArrays[i] = arr.get(i).isBinaryValue()
                            ? arr.get(i).asBinaryValue().asByteArray()
                            : new byte[0];
                    }

                    result.put(key, byteArrays);
                } else if (val.isMapValue()) {
                    result.put(key, valueToMap(val));
                }
            }
        }

        return result;
    }

    private static Map<Value, Value> toValueMap(Map<String, Value> map) {
        Map<Value, Value> result = new HashMap<>();

        for (Map.Entry<String, Value> entry : map.entrySet()) {
            result.put(ValueFactory.newString(entry.getKey()), entry.getValue());
        }

        return result;
    }
}
