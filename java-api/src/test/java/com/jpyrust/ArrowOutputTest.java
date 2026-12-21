package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.apache.arrow.memory.BufferAllocator;
import org.apache.arrow.memory.RootAllocator;
import org.apache.arrow.vector.BigIntVector;
import org.apache.arrow.vector.Float8Vector;
import org.apache.arrow.vector.VarCharVector;
import org.apache.arrow.vector.VectorSchemaRoot;
import org.apache.arrow.vector.ipc.ArrowStreamReader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

@EnabledIfEnvironmentVariable(named = "JPYRUST_PROVISION_TEST", matches = "true")
public class ArrowOutputTest {

    private static final String TASKS = String.join("\n",
            "import pyarrow",
            "from jpyrust import task",
            "",
            "",
            "@task(\"REPORT\")",
            "def report(data, args):",
            "    n = int(args)",
            "    return pyarrow.table({\"id\": list(range(n)), \"score\": [i / 2 for i in range(n)],",
            "                          \"name\": [f\"row{i}\" for i in range(n)]})",
            "");

    @TempDir(cleanup = CleanupMode.NEVER)
    static Path dir;

    static JPyRustBridge bridge;

    @BeforeAll
    static void start() throws Exception {
        Path modules = Files.createDirectories(dir.resolve("tasks"));
        Files.writeString(modules.resolve("arrow_tasks.py"), TASKS);
        bridge = new JPyRustBridge("arrow_output")
                .requirements(Files.writeString(dir.resolve("requirements.txt"), "pyarrow==26.0.1\n"))
                .moduleDir(modules)
                .timeouts(Duration.ofSeconds(300), Duration.ofSeconds(30));
        bridge.initialize(dir.resolve("work").toString());
    }

    @AfterAll
    static void stop() {
        bridge.close();
    }

    @Test
    public void aReturnedTableIsReadWithArrowJava() throws Exception {
        byte[] stream = bridge.call("REPORT", new byte[0], "100000");
        long rows = 0;
        try (BufferAllocator allocator = new RootAllocator();
                ArrowStreamReader reader = new ArrowStreamReader(new ByteArrayInputStream(stream), allocator)) {
            VectorSchemaRoot root = reader.getVectorSchemaRoot();
            assertEquals("id", root.getSchema().getFields().get(0).getName());
            while (reader.loadNextBatch()) {
                BigIntVector id = (BigIntVector) root.getVector("id");
                Float8Vector score = (Float8Vector) root.getVector("score");
                VarCharVector name = (VarCharVector) root.getVector("name");
                for (int i = 0; i < root.getRowCount(); i++) {
                    long expected = rows + i;
                    assertEquals(expected, id.get(i));
                    assertEquals(expected / 2.0, score.get(i));
                    assertEquals("row" + expected, name.getObject(i).toString());
                }
                rows += root.getRowCount();
            }
        }
        assertEquals(100_000, rows);
    }

    @Test
    public void anEmptyTableHasItsSchemaAndNoRows() throws Exception {
        byte[] stream = bridge.call("REPORT", new byte[0], "0");
        try (BufferAllocator allocator = new RootAllocator();
                ArrowStreamReader reader = new ArrowStreamReader(new ByteArrayInputStream(stream), allocator)) {
            assertEquals(3, reader.getVectorSchemaRoot().getSchema().getFields().size());
            long rows = 0;
            while (reader.loadNextBatch()) {
                rows += reader.getVectorSchemaRoot().getRowCount();
            }
            assertEquals(0, rows);
        }
    }
}
