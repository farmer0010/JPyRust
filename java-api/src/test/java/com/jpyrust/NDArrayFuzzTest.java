package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.code_intelligence.jazzer.junit.FuzzTest;
import java.util.Arrays;

class NDArrayFuzzTest {

    @FuzzTest(maxDuration = "60s")
    void npyBytesGiveAnArrayOrJPyRustException(byte[] input) {
        NDArray array;
        try {
            array = NDArray.fromNpy(input);
        } catch (JPyRustException expected) {
            return;
        }
        assertTrue(Arrays.stream(array.shape()).allMatch(dimension -> dimension >= 0), Arrays.toString(array.shape()));
        assertEquals(array, NDArray.fromNpy(array.toNpy()));
    }
}
