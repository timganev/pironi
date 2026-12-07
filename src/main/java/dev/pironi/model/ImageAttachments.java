package dev.pironi.model;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pictures a person attached to their message, kept as files and named in the message text.
 *
 * <p>A message stays a string everywhere it is stored, compressed and resumed; the picture is the
 * marker {@code [Image #1: /home/me/.pironi/images/….png]} inside it. Only when the message is
 * sent does the marker become an image part. A marker is honoured only when its file lies in the
 * store, so text that merely looks like one, in a tool result or a web page, cannot make Pironi
 * read some other file and send it to the provider.
 */
public final class ImageAttachments {
    /** Larger than any screenshot; a file beyond it is more likely a mistake than a picture. */
    static final long MAX_BYTES = 20L * 1024 * 1024;

    private static final Pattern MARKER = Pattern.compile("\\[Image #(\\d+): ([^\\]\\n]+)]");
    private static final Map<String, String> MEDIA_TYPES = Map.of(
            "png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg",
            "webp", "image/webp", "gif", "image/gif");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    /** A conversation resends its pictures on every turn; each file is encoded once. */
    private static final Map<Path, String> ENCODED = new ConcurrentHashMap<>();

    /**
     * Where pasted pictures are kept. It follows the Pironi home, so --portable and --pironi-home
     * keep them there too instead of leaving them in the user's own ~/.pironi.
     */
    private static volatile Path store = Path.of(System.getProperty("user.home"), ".pironi", "images");

    private ImageAttachments() {
    }

    public static Path defaultStore() {
        return store;
    }

    /** Points the picture store at {@code pironiHome/images}; called once at startup. */
    public static void useHome(Path pironiHome) {
        store = pironiHome.resolve("images");
    }

    /** @return the media type for a file name Pironi can attach, or null for anything else */
    public static String mediaType(Path file) {
        String name = file.getFileName() == null ? "" : file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? null : MEDIA_TYPES.get(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    /** Copies a picture into the store, so the conversation keeps it when the original is gone. */
    public static Path stash(Path source, Path store) throws IOException {
        String name = source.getFileName().toString();
        return stash(Files.readAllBytes(source), name.substring(name.lastIndexOf('.') + 1), store);
    }

    public static Path stash(byte[] bytes, String extension, Path store) throws IOException {
        Files.createDirectories(store);
        Path target = store.resolve(
                LocalDateTime.now().format(STAMP) + "." + extension.toLowerCase(Locale.ROOT));
        for (int i = 2; Files.exists(target); i++) {
            target = store.resolve(LocalDateTime.now().format(STAMP) + "-" + i + "."
                    + extension.toLowerCase(Locale.ROOT));
        }
        Files.write(target, bytes);
        return target;
    }

    public static String marker(int number, Path stored) {
        return "[Image #" + number + ": " + stored + "]";
    }

    /**
     * Writes a message's content: a plain string, or text and image parts when it names pictures.
     *
     * <p>A message without a picture is written exactly as before, byte for byte, so a provider's
     * prompt cache sees the same prefix it always did.
     */
    static void writeContent(ObjectNode message, String role, String content, Path store) {
        if (!"user".equals(role) || !content.contains("[Image #")) {
            message.put("content", content);
            return;
        }
        ArrayNode parts = message.arrayNode();
        StringBuilder text = new StringBuilder();
        Matcher matcher = MARKER.matcher(content);
        int from = 0;
        boolean attached = false;
        while (matcher.find()) {
            String url = dataUrl(Path.of(matcher.group(2)), store);
            if (url == null) continue;
            text.append(content, from, matcher.start()).append("[Image #").append(matcher.group(1)).append(']');
            parts.addObject().put("type", "text").put("text", text.toString());
            parts.addObject().put("type", "image_url").putObject("image_url").put("url", url);
            text.setLength(0);
            from = matcher.end();
            attached = true;
        }
        if (!attached) {
            message.put("content", content);
            return;
        }
        text.append(content, from, content.length());
        if (!text.isEmpty()) parts.addObject().put("type", "text").put("text", text.toString());
        message.set("content", parts);
    }

    private static String dataUrl(Path file, Path store) {
        Path normalized = file.toAbsolutePath().normalize();
        String mediaType = mediaType(normalized);
        if (mediaType == null || !normalized.startsWith(store.toAbsolutePath().normalize())) return null;
        return ENCODED.computeIfAbsent(normalized, path -> {
            try {
                if (!Files.isRegularFile(path) || Files.size(path) > MAX_BYTES) return null;
                return "data:" + mediaType + ";base64,"
                        + Base64.getEncoder().encodeToString(Files.readAllBytes(path));
            } catch (IOException e) {
                return null;
            }
        });
    }
}
