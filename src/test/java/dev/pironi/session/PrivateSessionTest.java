package dev.pironi.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.pironi.model.ChatMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/** Without --record-session nothing of the conversation may reach the disk. */
class PrivateSessionTest {
    @TempDir Path home;
    @TempDir Path workspace;

    private PersistentAgentMemory memory(boolean recording) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        return new PersistentAgentMemory(
                new SessionStore(home, mapper, recording),
                new ContextCompressor(8192, mapper),
                new SkillStore(home), mapper, "local-model", workspace, 8192, 10,
                new FindingsStore(home));
    }

    private void runOneTask(PersistentAgentMemory memory) {
        memory.begin("write a story about the sea");
        memory.record(ChatMessage.user("write a story about the sea"), 10, 0);
        memory.recordTool("read_file", null, "private tool output");
        memory.record(ChatMessage.assistant("Once upon a time"), 20, 30);
        memory.checkpoint(List.of(ChatMessage.user("write a story about the sea"),
                ChatMessage.assistant("Once upon a time")), "write a story about the sea");
        memory.rememberFindings(List.of("the sea is private"));
        memory.finished(true);
    }

    private static List<Path> filesUnder(Path dir) throws Exception {
        if (!Files.exists(dir)) return List.of();
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(Files::isRegularFile).toList();
        }
    }

    @Test void aPrivateRunWritesNoSessionFilesAndNoFindings() throws Exception {
        PersistentAgentMemory memory = memory(false);

        runOneTask(memory);

        assertEquals(List.of(), filesUnder(home.resolve("sessions")));
        assertEquals(List.of(), filesUnder(home.resolve("findings")));
        // The conversation still carries over inside the running session.
        assertEquals(2, memory.begin("make it shorter").size());
    }

    @Test void aRecordedRunKeepsTranscriptCheckpointIndexAndFindings() throws Exception {
        runOneTask(memory(true));

        List<String> names = filesUnder(home.resolve("sessions")).stream()
                .map(p -> p.getFileName().toString()).toList();
        assertTrue(names.contains("INDEX.md"), names.toString());
        assertTrue(names.stream().anyMatch(n -> n.endsWith(".jsonl")), names.toString());
        assertTrue(names.stream().anyMatch(n -> n.endsWith(".ckpt.json")), names.toString());
        assertFalse(new FindingsStore(home).load(workspace).isEmpty());
    }
}
