package bb.ultrahonk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class BarretenbergNativeTest {

    private static final Path CRS_DIR = Path.of(System.getProperty("user.home"), ".bb-crs");

    static boolean crsAvailable() {
        return Files.exists(CRS_DIR.resolve("bn254_g1.dat"))
            && Files.exists(CRS_DIR.resolve("bn254_g2.dat"));
    }

    @Test
    void createAndAllocate() throws Exception {
        try (BarretenbergNative bb = BarretenbergNative.create()) {
            assertNotNull(bb);

            long ptr = bb.bbmalloc(1024);

            assertNotEquals(0L, ptr);

            bb.bbfree(ptr);
        }
    }

    @Test
    @EnabledIf("crsAvailable")
    void initSrsFromLocalCache() throws Exception {
        try (BarretenbergNative bb = BarretenbergNative.create()) {
            bb.initSrsFromFiles(
                CRS_DIR.resolve("bn254_g1.dat"),
                CRS_DIR.resolve("bn254_g2.dat"),
                1024
            );
        }
    }

    @Test
    void initSrsRejectsInvalidPointCount() throws Exception {
        try (BarretenbergNative bb = BarretenbergNative.create()) {
            assertThrows(IllegalArgumentException.class,
                () -> bb.initSrs(new byte[0], 0, new byte[0]));

            assertThrows(IllegalArgumentException.class,
                () -> bb.initSrs(new byte[0], -1, new byte[0]));
        }
    }
}
