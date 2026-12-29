package com.jpyrust;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An immutable n-dimensional array that a task receives as a {@code numpy.ndarray} and can return as one. It is
 * stored as a NumPy {@code .npy} buffer in little-endian, row-major (C) order, so it crosses to Python without conversion.
 *
 * <pre>{@code
 * NDArray input = NDArray.of(new float[] {1, 2, 3, 4, 5, 6}, 2, 3);
 * NDArray output = bridge.call("NORMALIZE", input, "");
 * float[] values = output.toFloatArray();
 * }</pre>
 */
public final class NDArray {

    /**
     * The element types an {@code NDArray} can hold, named after their NumPy dtypes.
     */
    public enum DType {
        /**
         * {@code numpy.float32}, Java {@code float}.
         */
        FLOAT32("<f4", 4),
        /**
         * {@code numpy.float64}, Java {@code double}.
         */
        FLOAT64("<f8", 8),
        /**
         * {@code numpy.int8}, Java {@code byte}.
         */
        INT8("|i1", 1),
        /**
         * {@code numpy.int16}, Java {@code short}.
         */
        INT16("<i2", 2),
        /**
         * {@code numpy.int32}, Java {@code int}.
         */
        INT32("<i4", 4),
        /**
         * {@code numpy.int64}, Java {@code long}.
         */
        INT64("<i8", 8),
        /**
         * {@code numpy.uint8}, held in Java {@code byte}s read as unsigned; the usual type for image pixels.
         */
        UINT8("|u1", 1),
        /**
         * {@code numpy.bool_}, Java {@code boolean}.
         */
        BOOL("|b1", 1);

        private final String descr;
        private final int itemSize;

        DType(String descr, int itemSize) {
            this.descr = descr;
            this.itemSize = itemSize;
        }

        /**
         * The size of one element.
         *
         * @return bytes per element
         */
        public int itemSize() {
            return itemSize;
        }

        static DType fromDescr(String descr) {
            String normalized = descr.replace('=', '<');
            if (itemSizeOf(normalized) == 1) {
                normalized = "|" + normalized.substring(1);
            }
            for (DType type : values()) {
                if (type.descr.equals(normalized)) {
                    return type;
                }
            }
            throw new JPyRustException("Unsupported array dtype '" + descr + "' (supported: float32, float64, "
                    + "int8, int16, int32, int64, uint8, bool)");
        }

        private static int itemSizeOf(String descr) {
            try {
                return Integer.parseInt(descr.substring(2));
            } catch (RuntimeException e) {
                return -1;
            }
        }
    }

    private static final byte[] MAGIC = {(byte) 0x93, 'N', 'U', 'M', 'P', 'Y'};
    private static final Pattern DESCR = Pattern.compile("'descr':\\s*'([^']+)'");
    private static final Pattern FORTRAN = Pattern.compile("'fortran_order':\\s*(True|False)");
    private static final int MAX_HEADER_BYTES = 10_000;

    private final DType dtype;
    private final int[] shape;
    private final byte[] npy;
    private final int offset;

    private NDArray(DType dtype, int[] shape, byte[] npy, int offset) {
        this.dtype = dtype;
        this.shape = shape;
        this.npy = npy;
        this.offset = offset;
    }

    /**
     * Creates a {@link DType#FLOAT32} array from a copy of {@code values}.
     *
     * @param values the elements in row-major order
     * @param shape the dimensions in row-major order; none means a one-dimensional array of all the values
     * @return the array
     * @throws IllegalArgumentException if the shape does not hold exactly {@code values.length} values
     */
    public static NDArray of(float[] values, int... shape) {
        NDArray array = allocate(DType.FLOAT32, values.length, shape);
        array.buffer().asFloatBuffer().put(values);
        return array;
    }

    /**
     * Creates a {@link DType#FLOAT64} array from a copy of {@code values}.
     *
     * @param values the elements in row-major order
     * @param shape the dimensions in row-major order; none means a one-dimensional array of all the values
     * @return the array
     * @throws IllegalArgumentException if the shape does not hold exactly {@code values.length} values
     */
    public static NDArray of(double[] values, int... shape) {
        NDArray array = allocate(DType.FLOAT64, values.length, shape);
        array.buffer().asDoubleBuffer().put(values);
        return array;
    }

    /**
     * Creates a {@link DType#INT16} array from a copy of {@code values}.
     *
     * @param values the elements in row-major order
     * @param shape the dimensions in row-major order; none means a one-dimensional array of all the values
     * @return the array
     * @throws IllegalArgumentException if the shape does not hold exactly {@code values.length} values
     */
    public static NDArray of(short[] values, int... shape) {
        NDArray array = allocate(DType.INT16, values.length, shape);
        array.buffer().asShortBuffer().put(values);
        return array;
    }

    /**
     * Creates a {@link DType#INT32} array from a copy of {@code values}.
     *
     * @param values the elements in row-major order
     * @param shape the dimensions in row-major order; none means a one-dimensional array of all the values
     * @return the array
     * @throws IllegalArgumentException if the shape does not hold exactly {@code values.length} values
     */
    public static NDArray of(int[] values, int... shape) {
        NDArray array = allocate(DType.INT32, values.length, shape);
        array.buffer().asIntBuffer().put(values);
        return array;
    }

    /**
     * Creates a {@link DType#INT64} array from a copy of {@code values}.
     *
     * @param values the elements in row-major order
     * @param shape the dimensions in row-major order; none means a one-dimensional array of all the values
     * @return the array
     * @throws IllegalArgumentException if the shape does not hold exactly {@code values.length} values
     */
    public static NDArray of(long[] values, int... shape) {
        NDArray array = allocate(DType.INT64, values.length, shape);
        array.buffer().asLongBuffer().put(values);
        return array;
    }

    /**
     * Creates a {@link DType#BOOL} array from a copy of {@code values}.
     *
     * @param values the elements in row-major order
     * @param shape the dimensions in row-major order; none means a one-dimensional array of all the values
     * @return the array
     * @throws IllegalArgumentException if the shape does not hold exactly {@code values.length} values
     */
    public static NDArray of(boolean[] values, int... shape) {
        NDArray array = allocate(DType.BOOL, values.length, shape);
        for (int i = 0; i < values.length; i++) {
            array.npy[array.offset + i] = (byte) (values[i] ? 1 : 0);
        }
        return array;
    }

    /**
     * Creates a {@link DType#UINT8} array from a copy of {@code values}, for example image pixels.
     *
     * @param values the elements in row-major order, read as unsigned
     * @param shape the dimensions in row-major order; none means a one-dimensional array of all the values
     * @return the array
     * @throws IllegalArgumentException if the shape does not hold exactly {@code values.length} values
     */
    public static NDArray ofUInt8(byte[] values, int... shape) {
        NDArray array = allocate(DType.UINT8, values.length, shape);
        System.arraycopy(values, 0, array.npy, array.offset, values.length);
        return array;
    }

    /**
     * Creates a {@link DType#INT8} array from a copy of {@code values}.
     *
     * @param values the elements in row-major order
     * @param shape the dimensions in row-major order; none means a one-dimensional array of all the values
     * @return the array
     * @throws IllegalArgumentException if the shape does not hold exactly {@code values.length} values
     */
    public static NDArray ofInt8(byte[] values, int... shape) {
        NDArray array = allocate(DType.INT8, values.length, shape);
        System.arraycopy(values, 0, array.npy, array.offset, values.length);
        return array;
    }

    /**
     * Creates an array from a copy of the remaining bytes of {@code data}, which must already be little-endian in
     * row-major order. The buffer's position is not changed.
     *
     * @param dtype the element type
     * @param data the element bytes
     * @param shape the dimensions in row-major order; none means a one-dimensional array of all the values
     * @return the array
     * @throws IllegalArgumentException if the bytes are not a whole number of elements or do not fill the shape
     */
    public static NDArray wrap(DType dtype, ByteBuffer data, int... shape) {
        if (data.remaining() % dtype.itemSize != 0) {
            throw new IllegalArgumentException(data.remaining() + " bytes is not a whole number of " + dtype + " items");
        }
        NDArray array = allocate(dtype, data.remaining() / dtype.itemSize, shape);
        ByteBuffer source = data.duplicate();
        source.get(array.npy, array.offset, source.remaining());
        return array;
    }

    /**
     * Whether the bytes start like a NumPy {@code .npy} file. A task's result is an array when this is true.
     *
     * @param bytes the bytes to check
     * @return {@code true} if they start with the {@code .npy} magic
     */
    public static boolean isNpy(byte[] bytes) {
        if (bytes.length < MAGIC.length + 4) {
            return false;
        }
        for (int i = 0; i < MAGIC.length; i++) {
            if (bytes[i] != MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Reads a NumPy {@code .npy} buffer, such as the bytes of {@code numpy.save} or a task's array result. The bytes are not
     * copied, so do not change them afterwards.
     *
     * @param npy the {@code .npy} bytes
     * @return the array
     * @throws JPyRustException if the bytes are not a {@code .npy} array of a supported dtype in C order
     */
    public static NDArray fromNpy(byte[] npy) {
        if (!isNpy(npy)) {
            throw new JPyRustException("Not a NumPy .npy array (" + npy.length + " bytes)");
        }
        Header header = parseHeader(npy);
        long expected;
        try {
            expected = (long) count(header.shape) * header.dtype.itemSize;
        } catch (ArithmeticException e) {
            throw new JPyRustException("Array shape " + shapeTuple(header.shape) + " has more than 2^31 elements");
        }
        if (npy.length - header.dataOffset != expected) {
            throw new JPyRustException("Array data is " + (npy.length - header.dataOffset) + " bytes, expected " + expected);
        }
        return new NDArray(header.dtype, header.shape, npy, header.dataOffset);
    }

    record Header(DType dtype, int[] shape, int dataOffset) {
    }

    static Header parseHeader(byte[] npy) {
        int major = npy.length > 6 ? npy[6] : 0;
        int headerStart = major == 1 ? 10 : 12;
        if (npy.length < headerStart) {
            throw new JPyRustException("Malformed .npy header: " + npy.length + " bytes");
        }
        ByteBuffer header = ByteBuffer.wrap(npy).order(ByteOrder.LITTLE_ENDIAN);
        int headerLength = major == 1 ? Short.toUnsignedInt(header.getShort(8)) : header.getInt(8);
        if (headerLength < 0 || headerLength > MAX_HEADER_BYTES || headerStart + headerLength > npy.length) {
            throw new JPyRustException("Malformed .npy header: " + headerLength + " bytes");
        }
        String dict = new String(npy, headerStart, headerLength, StandardCharsets.ISO_8859_1);
        DType dtype = DType.fromDescr(group(DESCR, dict));
        if (group(FORTRAN, dict).equals("True")) {
            throw new JPyRustException("Fortran-ordered arrays are not supported; use numpy.ascontiguousarray");
        }
        String tuple = shapeOf(dict);
        int[] shape;
        try {
            shape = Arrays.stream(tuple.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .mapToInt(Integer::parseInt)
                    .toArray();
        } catch (NumberFormatException e) {
            throw new JPyRustException("Malformed .npy shape: (" + tuple + ")");
        }
        if (Arrays.stream(shape).anyMatch(dimension -> dimension < 0)) {
            throw new JPyRustException("Malformed .npy shape: (" + tuple + ")");
        }
        int offset = headerStart + headerLength;
        return new Header(dtype, shape, offset);
    }

    /**
     * The element type.
     *
     * @return the dtype
     */
    public DType dtype() {
        return dtype;
    }

    /**
     * The array's dimensions.
     *
     * @return a copy of the shape
     */
    public int[] shape() {
        return shape.clone();
    }

    /**
     * The number of dimensions.
     *
     * @return the length of the shape
     */
    public int ndim() {
        return shape.length;
    }

    /**
     * The number of elements, the product of the shape.
     *
     * @return the element count
     */
    public int size() {
        return count(shape);
    }

    /**
     * The element bytes, without copying them.
     *
     * @return a read-only little-endian view
     */
    public ByteBuffer data() {
        return buffer().asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
    }

    /**
     * Copies the elements to a Java array in row-major order.
     *
     * @return the elements
     * @throws IllegalStateException if the dtype is not {@link DType#FLOAT32}
     */
    public float[] toFloatArray() {
        float[] out = new float[size()];
        typedBuffer(DType.FLOAT32).asFloatBuffer().get(out);
        return out;
    }

    /**
     * Copies the elements to a Java array in row-major order.
     *
     * @return the elements
     * @throws IllegalStateException if the dtype is not {@link DType#FLOAT64}
     */
    public double[] toDoubleArray() {
        double[] out = new double[size()];
        typedBuffer(DType.FLOAT64).asDoubleBuffer().get(out);
        return out;
    }

    /**
     * Copies the elements to a Java array in row-major order.
     *
     * @return the elements
     * @throws IllegalStateException if the dtype is not {@link DType#INT16}
     */
    public short[] toShortArray() {
        short[] out = new short[size()];
        typedBuffer(DType.INT16).asShortBuffer().get(out);
        return out;
    }

    /**
     * Copies the elements to a Java array in row-major order.
     *
     * @return the elements
     * @throws IllegalStateException if the dtype is not {@link DType#INT32}
     */
    public int[] toIntArray() {
        int[] out = new int[size()];
        typedBuffer(DType.INT32).asIntBuffer().get(out);
        return out;
    }

    /**
     * Copies the elements to a Java array in row-major order.
     *
     * @return the elements
     * @throws IllegalStateException if the dtype is not {@link DType#INT64}
     */
    public long[] toLongArray() {
        long[] out = new long[size()];
        typedBuffer(DType.INT64).asLongBuffer().get(out);
        return out;
    }

    /**
     * Copies the elements to a Java array in row-major order.
     *
     * @return the elements
     * @throws IllegalStateException if the dtype is not {@link DType#BOOL}
     */
    public boolean[] toBooleanArray() {
        typedBuffer(DType.BOOL);
        boolean[] out = new boolean[size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = npy[offset + i] != 0;
        }
        return out;
    }

    /**
     * Copies the elements of a {@link DType#UINT8} or {@link DType#INT8} array to a Java array in row-major order.
     *
     * @return the elements
     * @throws IllegalStateException for any other dtype; use {@link #data()} for the raw bytes
     */
    public byte[] toByteArray() {
        if (dtype != DType.UINT8 && dtype != DType.INT8) {
            throw new IllegalStateException("Array is " + dtype + ", not UINT8 or INT8; use data() for raw bytes");
        }
        return Arrays.copyOfRange(npy, offset, npy.length);
    }

    /**
     * The array as a NumPy {@code .npy} file, which {@code numpy.load} reads.
     *
     * @return a copy of the {@code .npy} bytes
     */
    public byte[] toNpy() {
        return npy.clone();
    }

    byte[] npyBytes() {
        return npy;
    }

    boolean sameLayout(NDArray other) {
        return dtype == other.dtype && Arrays.equals(shape, other.shape);
    }

    static NDArray stack(List<NDArray> items) {
        NDArray first = items.get(0);
        int[] stacked = new int[first.shape.length + 1];
        stacked[0] = items.size();
        System.arraycopy(first.shape, 0, stacked, 1, first.shape.length);
        NDArray array = create(first.dtype, stacked);
        int position = array.offset;
        for (NDArray item : items) {
            if (!item.sameLayout(first)) {
                throw new IllegalArgumentException("Cannot stack " + item + " onto " + first);
            }
            int length = item.npy.length - item.offset;
            System.arraycopy(item.npy, item.offset, array.npy, position, length);
            position += length;
        }
        return array;
    }

    List<NDArray> unstack() {
        if (shape.length == 0) {
            throw new JPyRustException("Cannot split a 0-dimensional array along its first axis");
        }
        int[] itemShape = Arrays.copyOfRange(shape, 1, shape.length);
        int itemBytes = count(itemShape) * dtype.itemSize;
        List<NDArray> items = new ArrayList<>(shape[0]);
        for (int i = 0; i < shape[0]; i++) {
            NDArray item = create(dtype, itemShape);
            System.arraycopy(npy, offset + i * itemBytes, item.npy, item.offset, itemBytes);
            items.add(item);
        }
        return items;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof NDArray that && dtype == that.dtype && Arrays.equals(shape, that.shape)
                && Arrays.equals(npy, offset, npy.length, that.npy, that.offset, that.npy.length);
    }

    @Override
    public int hashCode() {
        return 31 * (31 * dtype.hashCode() + Arrays.hashCode(shape))
                + Arrays.hashCode(Arrays.copyOfRange(npy, offset, Math.min(npy.length, offset + 64)));
    }

    @Override
    public String toString() {
        return "NDArray[" + dtype.name().toLowerCase() + ", shape=" + shapeTuple(shape) + "]";
    }

    private ByteBuffer buffer() {
        return ByteBuffer.wrap(npy, offset, npy.length - offset).slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    private ByteBuffer typedBuffer(DType expected) {
        if (dtype != expected) {
            throw new IllegalStateException("Array is " + dtype + ", not " + expected);
        }
        return buffer();
    }

    private static NDArray allocate(DType dtype, int length, int[] shape) {
        int[] resolved = shape.length == 0 ? new int[] {length} : shape.clone();
        for (int dim : resolved) {
            if (dim < 0) {
                throw new IllegalArgumentException("Negative dimension in shape " + shapeTuple(resolved));
            }
        }
        if (count(resolved) != length) {
            throw new IllegalArgumentException("Shape " + shapeTuple(resolved) + " needs " + count(resolved)
                    + " values, got " + length);
        }
        return create(dtype, resolved);
    }

    private static NDArray create(DType dtype, int[] resolved) {
        int length = count(resolved);
        String dict = "{'descr': '" + dtype.descr + "', 'fortran_order': False, 'shape': " + shapeTuple(resolved) + ", }";
        int padding = 63 - (10 + dict.length()) % 64;
        byte[] header = (dict + " ".repeat(padding) + "\n").getBytes(StandardCharsets.ISO_8859_1);
        int offset = 10 + header.length;
        byte[] npy = new byte[Math.addExact(offset, Math.multiplyExact(length, dtype.itemSize))];
        System.arraycopy(MAGIC, 0, npy, 0, MAGIC.length);
        npy[6] = 1;
        npy[7] = 0;
        npy[8] = (byte) header.length;
        npy[9] = (byte) (header.length >>> 8);
        System.arraycopy(header, 0, npy, 10, header.length);
        return new NDArray(dtype, resolved, npy, offset);
    }

    private static int count(int[] shape) {
        long total = 1;
        for (int dim : shape) {
            total = Math.multiplyExact(total, dim);
        }
        return Math.toIntExact(total);
    }

    private static String shapeTuple(int[] shape) {
        if (shape.length == 1) {
            return "(" + shape[0] + ",)";
        }
        StringBuilder tuple = new StringBuilder("(");
        for (int i = 0; i < shape.length; i++) {
            if (i > 0) {
                tuple.append(", ");
            }
            tuple.append(shape[i]);
        }
        return tuple.append(')').toString();
    }

    private static String shapeOf(String dict) {
        int key = dict.indexOf("'shape':");
        int open = key < 0 ? -1 : dict.indexOf('(', key);
        int close = open < 0 ? -1 : dict.indexOf(')', open);
        if (close < 0 || !dict.substring(key + "'shape':".length(), open).isBlank()) {
            throw new JPyRustException("Malformed .npy header: " + dict.trim());
        }
        return dict.substring(open + 1, close);
    }

    private static String group(Pattern pattern, String dict) {
        Matcher matcher = pattern.matcher(dict);
        if (!matcher.find()) {
            throw new JPyRustException("Malformed .npy header: " + dict.trim());
        }
        return matcher.group(1);
    }
}
