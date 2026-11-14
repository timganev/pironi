package dev.pironi.cli;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Reads the desktop clipboard as text, for a Ctrl+V that reaches Pironi instead of the terminal.
 * A screenshot on the clipboard is written to a file and read as that file's path.
 *
 * <p>A Linux terminal pastes on Ctrl+Shift+V and hands a bare Ctrl+V to the program inside it.
 * Dictation tools do not know that: they put the text on the clipboard and press Ctrl+V, which
 * JLine reads as quoted-insert. Nothing appeared, and the pending quoted-insert then swallowed
 * the ESC of the next bracketed paste, so the prompt showed {@code [200~text[201~}.
 */
final class SystemClipboard {
    private static final long TIMEOUT_SECONDS = 2;

    private SystemClipboard() {
    }

    /** @return the clipboard text, or an empty string when there is none or no tool can read it */
    static String read() {
        String image = image(System.getProperty("os.name", ""), System.getenv("WAYLAND_DISPLAY"));
        if (!image.isEmpty()) return image;
        for (List<String> command : commands(System.getProperty("os.name", ""),
                System.getenv("WAYLAND_DISPLAY"))) {
            String text = run(command);
            if (!text.isEmpty()) return text;
        }
        return "";
    }

    /** Windows is absent on purpose: its terminals paste on Ctrl+V themselves. */
    static List<List<String>> commands(String osName, String waylandDisplay) {
        String os = osName.toLowerCase(Locale.ROOT);
        if (os.contains("mac")) return List.of(List.of("pbpaste"));
        if (!os.contains("linux")) return List.of();
        List<String> x11 = List.of("xclip", "-selection", "clipboard", "-o");
        if (waylandDisplay == null || waylandDisplay.isEmpty()) return List.of(x11);
        return List.of(List.of("wl-paste", "--no-newline", "--type", "text"), x11);
    }

    /**
     * A picture has no text to paste, and a terminal's own paste key does nothing with it. Saved
     * to Pironi's image store, its path is a paste the prompt already knows how to attach.
     *
     * @return the saved file's path, or an empty string when the clipboard holds text or nothing
     */
    private static String image(String osName, String waylandDisplay) {
        if (!osName.toLowerCase(Locale.ROOT).contains("linux")) return "";
        boolean wayland = waylandDisplay != null && !waylandDisplay.isEmpty();
        List<String> listTypes = wayland
                ? List.of("wl-paste", "--list-types")
                : List.of("xclip", "-selection", "clipboard", "-t", "TARGETS", "-o");
        if (!offersOnlyAPicture(new String(runBytes(listTypes), StandardCharsets.UTF_8))) return "";
        byte[] png = runBytes(wayland
                ? List.of("wl-paste", "--type", "image/png")
                : List.of("xclip", "-selection", "clipboard", "-t", "image/png", "-o"));
        if (png.length == 0) return "";
        try {
            return dev.pironi.model.ImageAttachments.stash(
                    png, "png", dev.pironi.model.ImageAttachments.defaultStore()).toString();
        } catch (IOException e) {
            return "";
        }
    }

    /** Text copied from a browser often carries a picture too; there the text is what was meant. */
    static boolean offersOnlyAPicture(String types) {
        boolean png = false;
        for (String type : types.split("\\R")) {
            String name = type.strip();
            if (name.equals("image/png")) png = true;
            if (name.startsWith("text/plain") || name.equals("UTF8_STRING") || name.equals("STRING")) {
                return false;
            }
        }
        return png;
    }

    /** A paste is text on a line: the same line breaks a bracketed paste would leave. */
    static String normalized(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static String run(List<String> command) {
        return normalized(new String(runBytes(command), StandardCharsets.UTF_8));
    }

    private static byte[] runBytes(List<String> command) {
        Process process = null;
        try {
            process = new ProcessBuilder(command)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            process.getOutputStream().close();
            Process started = process;
            // Read on another thread: a tool that never answers must not hold the prompt.
            var bytes = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    return started.getInputStream().readAllBytes();
                } catch (IOException e) {
                    return new byte[0];
                }
            });
            if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS) || process.exitValue() != 0) {
                return new byte[0];
            }
            return bytes.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new byte[0];
        } catch (Exception e) {
            return new byte[0];
        } finally {
            if (process != null) process.destroyForcibly();
        }
    }
}
