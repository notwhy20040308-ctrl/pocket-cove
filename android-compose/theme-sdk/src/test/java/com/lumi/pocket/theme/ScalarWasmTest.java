package com.lumi.pocket.theme;

import static org.junit.Assert.*;
import java.util.Arrays;
import java.util.Base64;
import java.util.Scanner;
import org.junit.Test;

public class ScalarWasmTest {
    private static byte[] fixture() {
        try (Scanner s = new Scanner(ScalarWasmTest.class.getResourceAsStream("/scalar-probe.base64"), "UTF-8")) {
            return Base64.getDecoder().decode(s.next());
        }
    }

    @Test public void rendersAndAcceptsDraggedCoordinates() {
        ScalarWasm module = ScalarWasm.load(fixture());
        for (int band = 0; band < 16; band++) {
            for (int x = 0; x < 256; x++) {
                int state = module.function("gesture").call(x, 0, 1, 0);
                assertEquals(255-x, state);
                int color = module.function("surface").call(band, 1, 0, state);
                assertEquals(0xff547080 | (((band*7+state)&63)<<16), color);
            }
        }
    }

    @Test public void partialOrExtendedModuleCannotActivate() {
        byte[] module = fixture();
        for (int length = 0; length < module.length; length++) {
            byte[] partial = Arrays.copyOf(module, length);
            assertThrows(IllegalArgumentException.class, () -> ScalarWasm.load(partial));
        }
        byte[] trailing = Arrays.copyOf(module,module.length+1);
        assertThrows(IllegalArgumentException.class, () -> ScalarWasm.load(trailing));
        byte[] wrongOpcode = module.clone();
        wrongOpcode[wrongOpcode.length-2] = 0x10;
        assertThrows(IllegalArgumentException.class, () -> ScalarWasm.load(wrongOpcode));
    }
}
