package dev.pironi.cli;

import dev.pironi.model.ImageAttachments;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a pasted picture into {@code [Image #1]} on the prompt and into an attachment when sent.
 *
 * <p>A terminal cannot paste pixels. What arrives is a path: the one a file manager or a dragged
 * file leaves, or the one {@link SystemClipboard} wrote the clipboard's picture to. A paste that
 * is exactly one picture file is attached; anything else is ordinary text.
 */
final class PastedImages {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\[Image #(\\d+)]");

    private final Path store;
    private final Map<Integer, Path> waiting = new HashMap<>();
    /** Numbers run through the session, so a later picture is never mistaken for an earlier one. */
    private int count;

    PastedImages(Path store) {
        this.store = store;
    }

    /** @return the stand-in for the prompt, or null when the paste is not one picture file */
    String attach(String pasted) {
        Path file = imageFile(pasted);
        if (file == null) return null;
        try {
            Path stored = file.startsWith(store.toAbsolutePath().normalize())
                    ? file : ImageAttachments.stash(file, store);
            waiting.put(++count, stored);
            return placeholder(count);
        } catch (IOException e) {
            return null;
        }
    }

    /** Names the file behind each stand-in; one the person typed themselves is left as typed. */
    String expand(String line) {
        if (line == null || line.isEmpty() || waiting.isEmpty()) return line;
        Matcher matcher = PLACEHOLDER.matcher(line);
        StringBuilder expanded = new StringBuilder();
        while (matcher.find()) {
            Path stored = waiting.get(parsed(matcher.group(1)));
            String replacement = stored == null
                    ? matcher.group()
                    : ImageAttachments.marker(parsed(matcher.group(1)), stored);
            matcher.appendReplacement(expanded, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(expanded);
        return expanded.toString();
    }

    /** A picture pasted and then deleted from the line is not sent with the next one. */
    void clear() {
        waiting.clear();
    }

    static String placeholder(int number) {
        return "[Image #" + number + "]";
    }

    /** @return the picture file a paste names, or null when it is anything else */
    static Path imageFile(String pasted) {
        if (pasted == null) return null;
        String text = pasted.strip();
        if (text.isEmpty() || text.length() > 4096 || text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            return null;
        }
        boolean quoted = text.length() > 1
                && (text.charAt(0) == '\'' || text.charAt(0) == '"')
                && text.charAt(text.length() - 1) == text.charAt(0);
        if (quoted) text = text.substring(1, text.length() - 1);
        try {
            Path file;
            if (text.startsWith("file://")) {
                file = Path.of(URI.create(text));
            } else {
                // A file dragged onto a terminal arrives with its spaces escaped.
                if (!quoted) text = text.replace("\\ ", " ");
                if (text.startsWith("~/")) text = System.getProperty("user.home") + text.substring(1);
                file = Path.of(text);
            }
            if (!file.isAbsolute() || ImageAttachments.mediaType(file) == null) return null;
            file = file.normalize();
            return Files.isRegularFile(file) && Files.size(file) > 0 ? file : null;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static int parsed(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
