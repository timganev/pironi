package dev.pironi.cli;

import dev.pironi.model.ImageAttachments;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PastedImagesTest {
    @TempDir
    Path home;

    @Test
    void aPastedPictureFileStandsAsOneWordAndIsNamedWhenTheLineIsSent() throws Exception {
        Path shot = Files.write(home.resolve("Screenshot From 2026-11-14.png"), new byte[]{1, 2});
        Path store = home.resolve("images");
        PastedImages images = new PastedImages(store);

        assertEquals("[Image #1]", images.attach(shot.toString()));
        String sent = images.expand("what is on [Image #1]?");

        Path stored;
        try (var files = Files.list(store)) {
            stored = files.findFirst().orElseThrow();
        }
        assertEquals("what is on " + ImageAttachments.marker(1, stored) + "?", sent);
        assertEquals(2, Files.size(stored));
    }

    @Test
    void thePathFormsATerminalAndAFileManagerLeaveAreAllRead() throws Exception {
        Path shot = Files.write(home.resolve("my shot.JPG"), new byte[]{1});

        assertEquals(shot, PastedImages.imageFile("'" + shot + "'"));
        assertEquals(shot, PastedImages.imageFile(shot.toString().replace(" ", "\\ ")));
        assertEquals(shot, PastedImages.imageFile(shot.toUri().toString() + "\n"));
    }

    @Test
    void textThatIsNotOnePictureFileStaysText() throws Exception {
        Path shot = Files.write(home.resolve("shot.png"), new byte[]{1});
        Path notes = Files.write(home.resolve("notes.txt"), new byte[]{1});

        assertNull(PastedImages.imageFile("look at " + shot));
        assertNull(PastedImages.imageFile(shot + "\n" + shot));
        assertNull(PastedImages.imageFile(notes.toString()));
        assertNull(PastedImages.imageFile(home.resolve("missing.png").toString()));
        assertNull(PastedImages.imageFile("shot.png"));
        assertNull(new PastedImages(home.resolve("images")).attach("plain words"));
    }

    @Test
    void aStandInThePersonTypedOrOneAlreadySentIsLeftAsTyped() throws Exception {
        Path shot = Files.write(home.resolve("shot.png"), new byte[]{1});
        PastedImages images = new PastedImages(home.resolve("images"));

        assertEquals("[Image #7]", images.expand("[Image #7]"));
        images.attach(shot.toString());
        assertTrue(images.expand("[Image #1] [Image #2]").endsWith("] [Image #2]"));
        images.clear();
        assertEquals("[Image #1]", images.expand("[Image #1]"));
        assertEquals("[Image #2]", images.attach(shot.toString()));
    }
}
