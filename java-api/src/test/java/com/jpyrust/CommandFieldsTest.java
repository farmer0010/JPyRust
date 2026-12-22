package com.jpyrust;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

public class CommandFieldsTest {

    private final JPyRustBridge bridge = new JPyRustBridge("command_fields");

    @Test
    public void taskNamesThatWouldSplitTheProtocolLineAreRejectedBeforeAnythingIsSent() {
        assertThrows(IllegalArgumentException.class, () -> bridge.call("ECHO ../../escaped", new byte[0], ""));
        assertThrows(IllegalArgumentException.class, () -> bridge.call("ECHO\n@0 EXECUTE SECRET x y", new byte[0], ""));
        assertThrows(IllegalArgumentException.class, () -> bridge.call("", new byte[0], ""));
        assertThrows(IllegalArgumentException.class, () -> bridge.callStream("ECHO\tX", new byte[0], ""));
    }

    @Test
    public void metadataWithLineBreaksIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> bridge.sendTask("ECHO", "m\n@0 EXECUTE SECRET z w"));
        assertThrows(IllegalArgumentException.class, () -> bridge.sendTask("ECHO", "m\r"));
    }

    @Test
    public void ordinaryNamesAndMetadataPass() {
        assertDoesNotThrow(() -> JPyRustBridge.requireCommandFields("my_task.v2", "640 480 3"));
        assertDoesNotThrow(() -> JPyRustBridge.requireCommandFields("요약", ""));
    }
}
