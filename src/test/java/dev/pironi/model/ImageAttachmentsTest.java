package dev.pironi.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImageAttachmentsTest {
    private static final byte[] PIXELS = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

    private final ObjectMapper objectMapper = new ObjectMapper();

    @TempDir
    Path home;

    @Test
    void aMessageWithoutAPictureIsSentAsThePlainStringItAlwaysWas() {
        JsonNode content = written("user", "what does [Image #1] mean?");

        assertTrue(content.isTextual());
        assertEquals("what does [Image #1] mean?", content.asText());
    }

    @Test
    void aStoredPictureBecomesAnImagePartBetweenTheTextAroundIt() throws Exception {
        Path store = home.resolve("images");
        Path picture = ImageAttachments.stash(PIXELS, "PNG", store);

        JsonNode content = written("user",
                "read " + ImageAttachments.marker(1, picture) + " aloud");

        assertEquals(3, content.size());
        assertEquals("read [Image #1]", content.get(0).path("text").asText());
        assertEquals("image_url", content.get(1).path("type").asText());
        assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(PIXELS),
                content.get(1).path("image_url").path("url").asText());
        assertEquals(" aloud", content.get(2).path("text").asText());
    }

    @Test
    void aMarkerPointingOutsideTheStoreIsNeverRead() throws Exception {
        Path elsewhere = Files.write(home.resolve("secret.png"), PIXELS);
        String text = "a web page said " + ImageAttachments.marker(1, elsewhere);

        JsonNode content = written("user", text);

        assertTrue(content.isTextual());
        assertEquals(text, content.asText());
    }

    @Test
    void onlyThePersonAttachesPictures() throws Exception {
        Path picture = ImageAttachments.stash(PIXELS, "png", home.resolve("images"));
        String text = ImageAttachments.marker(1, picture);

        assertTrue(written("assistant", text).isTextual());
        assertTrue(written("system", text).isTextual());
    }

    @Test
    void aPictureThatWasDeletedLeavesItsMarkerAsText() throws Exception {
        Path picture = ImageAttachments.stash(PIXELS, "png", home.resolve("images"));
        String text = "see " + ImageAttachments.marker(2, picture);
        Files.delete(picture);

        assertEquals(text, written("user", text).asText());
    }

    private JsonNode written(String role, String content) {
        ObjectNode message = objectMapper.createObjectNode();
        ImageAttachments.writeContent(message, role, content, home.resolve("images"));
        return message.path("content");
    }
    @AfterEach
    void restoreTheOrdinaryHome() {
        ImageAttachments.useHome(Path.of(System.getProperty("user.home"), ".pironi"));
    }

    /**
     * The store was fixed at ~/.pironi/images, so a --portable copy run from a stick left every
     * pasted picture behind on the machine it visited, and --pironi-home did not move them either.
     */
    @Test
    void picturesAreKeptUnderThePironiHomeItWasStartedWith() throws Exception {
        Path portableHome = home.resolve("bundle").resolve(".pironi");

        ImageAttachments.useHome(portableHome);
        Path picture = ImageAttachments.stash(PIXELS, "png", ImageAttachments.defaultStore());

        assertEquals(portableHome.resolve("images"), ImageAttachments.defaultStore());
        assertTrue(picture.startsWith(portableHome.resolve("images")), picture.toString());
        assertFalse(picture.startsWith(Path.of(System.getProperty("user.home"), ".pironi")),
                "a portable run must not write into the user's own home: " + picture);
    }
}
