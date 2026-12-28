package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

public class RemoteProtocolTest {

    private static byte[] frame(byte[] data, boolean compressed) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        RemoteProtocol.writeData(out, data, compressed);
        out.flush();
        return bytes.toByteArray();
    }

    private static byte[] read(byte[] frame, int limit, boolean compressed) throws IOException {
        return RemoteProtocol.readData(new DataInputStream(new ByteArrayInputStream(frame)), limit, compressed);
    }

    @Test
    public void framesRoundTripAndOnlyCompressibleDataIsDeflated() throws IOException {
        byte[] text = "detections: person 0.93, car 0.71; ".repeat(20_000).getBytes(StandardCharsets.UTF_8);
        byte[] noise = new byte[200_000];
        new Random(1).nextBytes(noise);
        byte[] small = "short".getBytes(StandardCharsets.UTF_8);
        for (byte[] data : List.of(text, noise, small, new byte[0])) {
            assertArrayEquals(data, read(frame(data, true), Integer.MAX_VALUE, true));
            assertArrayEquals(data, read(frame(data, false), Integer.MAX_VALUE, false));
        }
        assertEquals(4 + small.length, frame(small, false).length);
        assertTrue(frame(text, true).length < text.length / 10, "text was not compressed");
        byte[] noiseFrame = frame(noise, true);
        assertEquals(RemoteProtocol.RAW, noiseFrame[0]);
        assertEquals(1 + 4 + noise.length, noiseFrame.length);
        assertEquals(RemoteProtocol.RAW, frame(small, true)[0]);
    }

    @Test
    public void malformedCompressedFramesAreRejected() throws IOException {
        byte[] text = "abc".repeat(10_000).getBytes(StandardCharsets.UTF_8);
        byte[] good = frame(text, true);
        assertEquals(RemoteProtocol.DEFLATED, good[0]);

        byte[] overLimit = good.clone();
        assertThrows(IOException.class, () -> read(overLimit, text.length - 1, true));

        byte[] wrongLength = good.clone();
        wrongLength[4] = (byte) (wrongLength[4] + 1);
        assertThrows(IOException.class, () -> read(wrongLength, Integer.MAX_VALUE, true));

        byte[] unknownMode = good.clone();
        unknownMode[0] = 9;
        assertThrows(IOException.class, () -> read(unknownMode, Integer.MAX_VALUE, true));

        byte[] corrupt = good.clone();
        Arrays.fill(corrupt, 9, corrupt.length, (byte) 0x55);
        assertThrows(IOException.class, () -> read(corrupt, Integer.MAX_VALUE, true));

        byte[] truncated = Arrays.copyOf(good, good.length - 3);
        assertThrows(IOException.class, () -> read(truncated, Integer.MAX_VALUE, true));
    }
}
