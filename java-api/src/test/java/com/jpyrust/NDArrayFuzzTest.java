package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.code_intelligence.jazzer.api.FuzzedDataProvider;
import com.code_intelligence.jazzer.junit.FuzzTest;
import java.util.Arrays;
import org.junit.jupiter.api.condition.DisabledIf;

@DisabledIf(value = "com.jpyrust.internal.NativeLoader#isMusl", disabledReason = "Jazzer's native agent needs glibc")
class NDArrayFuzzTest {

    @FuzzTest(maxDuration = "60s")
    void npyBytesGiveAnArrayOrJPyRustException(FuzzedDataProvider data) {
        byte[] input = data.consumeRemainingAsBytes();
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
