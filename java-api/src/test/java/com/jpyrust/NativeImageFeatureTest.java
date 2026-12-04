package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

public class NativeImageFeatureTest {

    @Test
    public void jniAccessIsWrittenAsReachabilityMetadata() throws Exception {
        Map<Class<?>, List<Member>> access = NativeImageFeature.jniAccess();
        assertTrue(access.containsKey(JPyRustBridge.class));
        assertTrue(access.containsKey(GpuOutOfMemoryException.class));

        List<String> entries = new ArrayList<>();
        access.forEach((type, members) -> {
            List<String> methods = new ArrayList<>();
            List<String> fields = new ArrayList<>();
            for (Member member : members) {
                if (member instanceof Field) {
                    fields.add("{ \"name\": \"" + member.getName() + "\" }");
                } else {
                    Executable executable = (Executable) member;
                    String name = executable instanceof Constructor ? "<init>" : executable.getName();
                    String parameters = Arrays.stream(executable.getParameterTypes())
                            .map(parameter -> "\"" + parameter.getTypeName() + "\"")
                            .collect(Collectors.joining(", "));
                    methods.add("{ \"name\": \"" + name + "\", \"parameterTypes\": [" + parameters + "] }");
                }
            }
            entries.add("    { \"type\": \"" + type.getName() + "\", \"jniAccessible\": true, \"methods\": ["
                    + String.join(", ", methods) + "], \"fields\": [" + String.join(", ", fields) + "] }");
        });
        Path output = Path.of("build", "native-image-feature", "reachability-metadata.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, "{\n  \"reflection\": [\n" + String.join(",\n", entries) + "\n  ]\n}\n");
        assertEquals(access.size(), entries.size());
    }
}
