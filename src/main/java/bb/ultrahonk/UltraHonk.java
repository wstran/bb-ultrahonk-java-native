package bb.ultrahonk;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.zip.GZIPInputStream;

/**
 * High-level UltraHonk prover and verifier.
 *
 * <p>Wraps {@link BarretenbergNative} and {@link CrsLoader} into a fluent API
 * for the common case: load a compiled Noir circuit and a witness, generate
 * a proof, and verify it.
 *
 * <p>Example:
 * <pre>{@code
 * try (UltraHonk honk = UltraHonk.create()) {
 *     honk.initSrs(1 << 18);
 *
 *     Map<String, Object> result = honk.prove(circuitJsonPath, witnessGzPath);
 *
 *     byte[][] proof        = (byte[][]) result.get("proof");
 *     byte[][] publicInputs = (byte[][]) result.get("public_inputs");
 *     byte[]   vkBytes      = (byte[]) ((Map<?, ?>) result.get("vk")).get("bytes");
 *
 *     boolean valid = honk.verify(vkBytes, publicInputs, proof);
 * }
 * }</pre>
 *
 * <p><b>Thread safety:</b> the underlying native runtime holds global state.
 * Use one instance per thread or guard calls with external synchronization.
 */
public final class UltraHonk implements AutoCloseable {

    private final BarretenbergNative bb;

    private final CrsLoader crsLoader;

    private UltraHonk(BarretenbergNative bb, CrsLoader crsLoader) {
        this.bb = bb;
        this.crsLoader = crsLoader;
    }

    /** Create with the default CRS cache directory ({@code ~/.bb-crs/}). */
    public static UltraHonk create() throws IOException {
        return new UltraHonk(BarretenbergNative.create(), new CrsLoader());
    }

    /** Create with a custom CRS cache directory. */
    public static UltraHonk create(Path crsCacheDir) throws IOException {
        return new UltraHonk(BarretenbergNative.create(), new CrsLoader(crsCacheDir));
    }

    /**
     * Initialize the BN254 SRS. Must be called once before proving.
     *
     * @param numPoints number of G1 points (must be at least the circuit subgroup size)
     */
    public void initSrs(int numPoints) throws IOException {
        crsLoader.initSrs(bb, numPoints);
    }

    /**
     * Prove a circuit (poseidon2 oracle hash).
     *
     * @param circuitJsonPath compiled circuit JSON
     * @param witnessGzPath   witness {@code .gz} from {@code nargo execute}
     * @return result map with {@code "proof"}, {@code "public_inputs"}, {@code "vk"} keys
     */
    public Map<String, Object> prove(Path circuitJsonPath, Path witnessGzPath) throws IOException {
        CircuitLoader circuit = CircuitLoader.load(circuitJsonPath);

        byte[] acir = circuit.rawBytecode();

        byte[] witness = decompressGz(witnessGzPath);

        return bb.circuitProve(acir, witness, "poseidon2");
    }

    /**
     * Prove with the keccak oracle hash (for EVM/Solidity verification).
     */
    public Map<String, Object> proveKeccak(Path circuitJsonPath, Path witnessGzPath) throws IOException {
        CircuitLoader circuit = CircuitLoader.load(circuitJsonPath);

        byte[] acir = circuit.rawBytecode();

        byte[] witness = decompressGz(witnessGzPath);

        return bb.circuitProve(acir, witness, "keccak");
    }

    /**
     * Prove from raw bytes.
     */
    public Map<String, Object> prove(byte[] acirBytecode, byte[] witness) throws IOException {
        return bb.circuitProve(acirBytecode, witness, "poseidon2");
    }

    /**
     * Verify a proof (poseidon2).
     */
    public boolean verify(byte[] vk, byte[][] publicInputs, byte[][] proof) throws IOException {
        return bb.circuitVerify(vk, publicInputs, proof, "poseidon2");
    }

    /**
     * Verify a proof (keccak/EVM).
     */
    public boolean verifyKeccak(byte[] vk, byte[][] publicInputs, byte[][] proof) throws IOException {
        return bb.circuitVerify(vk, publicInputs, proof, "keccak");
    }

    /**
     * Compute the verification key without proving.
     */
    public Map<String, Object> computeVk(Path circuitJsonPath) throws IOException {
        CircuitLoader circuit = CircuitLoader.load(circuitJsonPath);

        byte[] acir = circuit.rawBytecode();

        return bb.circuitComputeVk(acir, "poseidon2");
    }

    /** Returns the underlying native runtime. */
    public BarretenbergNative bb() {
        return bb;
    }

    @Override
    public void close() {
        bb.close();
    }

    private static byte[] decompressGz(Path gzPath) throws IOException {
        Objects.requireNonNull(gzPath, "gzPath");

        try (GZIPInputStream gis = new GZIPInputStream(Files.newInputStream(gzPath))) {
            return gis.readAllBytes();
        }
    }
}
