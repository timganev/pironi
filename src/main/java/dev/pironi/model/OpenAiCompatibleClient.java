package dev.pironi.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class OpenAiCompatibleClient implements ModelClient {
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final URI endpoint;
    private final String model;
    private final String apiKey;
    private final Duration timeout;
    private final int maxOutputTokens;
    private final ReasoningGuard reasoningGuard;
    private final boolean deepSeekThinking;
    private volatile boolean jsonSchemaSupported;
    /**
     * Calls left before json_schema is offered again after a rejection.
     *
     * <p>One 400 used to turn structured output off for the life of the client, which is the life
     * of the session. A provider that genuinely cannot do schemas says so every time and this
     * costs it one wasted request per stretch; a provider that said it once because of a passing
     * fault gets asked again instead of being written off on a single answer.
     */
    private volatile int callsBeforeSchemaRetry;
    private static final int SCHEMA_RETRY_AFTER_CALLS = 20;
    /** How far the retry may raise the output budget when reasoning ate all of it. */
    static final int MAX_OUTPUT_BUDGET = 32_768;
    /** Attempts at getting an answer out of the transport, before the protocol is even read. */
    private static final int MAX_TRANSPORT_ATTEMPTS = 4;
    private static final long RETRY_BACKOFF_MILLIS = 1_000;
    /** A Retry-After longer than this is not waited out in full; the turn would look hung. */
    private static final long MAX_RETRY_AFTER_MILLIS = 60_000;

    public OpenAiCompatibleClient(
            URI baseUri,
            String model,
            String apiKey,
            Duration timeout,
            int maxOutputTokens
    ) {
        this(baseUri, model, apiKey, timeout, maxOutputTokens, ReasoningGuard.OFF);
    }

    public OpenAiCompatibleClient(
            URI baseUri,
            String model,
            String apiKey,
            Duration timeout,
            int maxOutputTokens,
            ReasoningGuard reasoningGuard
    ) {
        this(
                defaultHttpClient(),
                new ObjectMapper(),
                chatCompletionsEndpoint(baseUri),
                model,
                apiKey,
                timeout,
                maxOutputTokens,
                reasoningGuard,
                false
        );
    }

    /** Pins HTTP/1.1. */
    private static HttpClient defaultHttpClient() {
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    public static OpenAiCompatibleClient deepSeek(
            URI baseUri,
            String model,
            String apiKey,
            Duration timeout,
            int maxOutputTokens
    ) {
        return new OpenAiCompatibleClient(
                defaultHttpClient(),
                new ObjectMapper(),
                chatCompletionsEndpoint(baseUri),
                model,
                apiKey,
                timeout,
                maxOutputTokens,
                true
        );
    }

    private static URI chatCompletionsEndpoint(URI baseUri) {
        String base = baseUri.toString();
        return URI.create((base.endsWith("/") ? base : base + "/") + "chat/completions");
    }

    OpenAiCompatibleClient(
            HttpClient httpClient,
            ObjectMapper objectMapper,
            URI endpoint,
            String model,
            String apiKey,
            Duration timeout,
            int maxOutputTokens
    ) {
        this(
                httpClient,
                objectMapper,
                endpoint,
                model,
                apiKey,
                timeout,
                maxOutputTokens,
                false
        );
    }

    OpenAiCompatibleClient(
            HttpClient httpClient,
            ObjectMapper objectMapper,
            URI endpoint,
            String model,
            String apiKey,
            Duration timeout,
            int maxOutputTokens,
            boolean deepSeekThinking
    ) {
        this(httpClient, objectMapper, endpoint, model, apiKey, timeout, maxOutputTokens,
                ReasoningGuard.OFF, deepSeekThinking);
    }

    OpenAiCompatibleClient(
            HttpClient httpClient,
            ObjectMapper objectMapper,
            URI endpoint,
            String model,
            String apiKey,
            Duration timeout,
            int maxOutputTokens,
            ReasoningGuard reasoningGuard,
            boolean deepSeekThinking
    ) {
        this.httpClient = httpClient;
        this.objectMapper = objectMapper;
        this.endpoint = endpoint;
        this.model = model;
        this.apiKey = apiKey;
        this.timeout = timeout;
        this.maxOutputTokens = maxOutputTokens;
        this.reasoningGuard = reasoningGuard;
        this.deepSeekThinking = deepSeekThinking;
        this.jsonSchemaSupported = !deepSeekThinking;
    }

    @Override
    public ModelResponse chat(List<ChatMessage> messages) throws IOException, InterruptedException {
        return chat(messages, true);
    }

    @Override
    public ModelResponse chatText(List<ChatMessage> messages) throws IOException, InterruptedException {
        return chat(messages, false);
    }

    /**
     * One output token after the prefix, so a local server caches the system prompt while the user
     * is still typing; the first real request then reads only the question (14.11: the system prompt
     * alone is ~7.4k tokens, ~3.7 s of reading on a B70 with Qwen3.8). Only a server on this machine:
     * a paid provider would bill the whole prompt for nothing.
     */
    @Override
    public void warmUp(List<ChatMessage> prefix) throws IOException, InterruptedException {
        if (!loopback(endpoint)) return;
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("model", model);
        payload.put("stream", false);
        payload.put("max_tokens", 1);
        ArrayNode messageArray = payload.putArray("messages");
        for (ChatMessage message : prefix) {
            messageArray.addObject().put("role", message.role()).put("content", message.content());
        }
        messageArray.addObject().put("role", "user").put("content", ".");
        HttpRequest.Builder request = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Content-Type", "application/json");
        if (apiKey != null && !apiKey.isBlank()) request.header("Authorization", "Bearer " + apiKey);
        httpClient.send(request.POST(HttpRequest.BodyPublishers.ofString(
                objectMapper.writeValueAsString(payload))).build(), HttpResponse.BodyHandlers.discarding());
    }

    static boolean loopback(URI endpoint) {
        String host = endpoint.getHost();
        return host != null && (host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]")
                || host.equals("::1"));
    }

    /**
     * Whether this call asks for a json_schema, re-arming it once the countdown from the last
     * rejection has run out.
     */
    private synchronized boolean offerSchema() {
        if (jsonSchemaSupported) return true;
        if (callsBeforeSchemaRetry > 0 && --callsBeforeSchemaRetry == 0) {
            jsonSchemaSupported = true;
            return true;
        }
        return false;
    }

    private ModelResponse chat(List<ChatMessage> messages, boolean structured)
            throws IOException, InterruptedException {
        long startNanos = System.nanoTime();
        // A guarded local model gets one more try when it thought until it was stopped and never
        // answered; see thinkingRescue below.
        int maxAttempts = deepSeekThinking ? 3 : reasoningGuard.enabled() ? 2 : 1;
        int requestAttempts = 0;
        String fallbackFrom = "";
        long totalDurationNanos = 0;
        int outputBudget = maxOutputTokens;
        boolean offerSchema = offerSchema();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            boolean plainRecovery = structured && deepSeekThinking && attempt == maxAttempts;
            boolean thinkingRescue = !deepSeekThinking && attempt > 1;
            String schemaFailure = null;
            TimedResponse timed = send(messages, structured && !plainRecovery, offerSchema,
                    plainRecovery, thinkingRescue, outputBudget);
            requestAttempts++;
            totalDurationNanos += timed.durationNanos();
            HttpResponse<String> response = timed.response();
            if (structured && offerSchema && schemaUnsupported(response)) {
                schemaFailure = "HTTP " + response.statusCode() + ": " + safeError(response.body());
                fallbackFrom = "json_schema";
                jsonSchemaSupported = false;
                callsBeforeSchemaRetry = SCHEMA_RETRY_AFTER_CALLS;
                offerSchema = false;
                timed = send(messages, true, false, false);
                requestAttempts++;
                totalDurationNanos += timed.durationNanos();
                response = timed.response();
            }

            if (structured && deepSeekThinking && !plainRecovery
                    && response.statusCode() / 100 != 2 && responseFormatUnsupported(response)) {
                fallbackFrom = schemaFailure == null ? "json_object" : "json_schema,json_object";
                plainRecovery = true;
                timed = send(messages, false, false, true);
                requestAttempts++;
                totalDurationNanos += timed.durationNanos();
                response = timed.response();
            }

            if (response.statusCode() / 100 != 2) {
                if (schemaFailure != null) {
                    throw new IOException(
                            "Provider rejected json_schema (" + schemaFailure
                                    + "); json_object fallback returned HTTP "
                                    + response.statusCode() + ": " + safeError(response.body())
                    );
                }
                throw new IOException(
                        "Provider returned HTTP " + response.statusCode() + ": "
                                + safeError(response.body())
                );
            }

            JsonNode body = objectMapper.readTree(response.body());
            JsonNode choice = body.path("choices").path(0);
            String finishReason = choice.path("finish_reason").asText("unknown");
            JsonNode message = choice.path("message");
            if (!message.isObject()) {
                throw new IOException("Provider response has no choices[0].message object");
            }
            String content = responseContent(message.get("content"));
            if (content.isBlank() && !deepSeekThinking && attempt < maxAttempts) {
                // The model thought in a circle until the budget, the repetition check or the
                // output limit stopped it, and the answer never began. Asking the same question
                // again walks the same circle, so the retry says to stop thinking and act, with
                // thinking switched off. Anything else empty is not a loop and is not retried.
                if ((looped(finishReason) || budgetSpent(finishReason)) && reasoningLength(message) > 0) {
                    fallbackFrom = "thinking-loop:" + finishReason;
                    continue;
                }
                maxAttempts = attempt;
            }
            if (content.isBlank() && attempt < maxAttempts) {
                // A thinking model can spend its whole output budget reasoning and never begin the
                // answer; the response then carries reasoning_content, no content, and
                // finish_reason=length. Sending the identical request again does the identical
                // thing, three times, and reports a provider fault that is not one.
                if ("length".equals(finishReason)) {
                    outputBudget = Math.min(outputBudget * 2, MAX_OUTPUT_BUDGET);
                }
                continue;
            }
            if (content.isBlank()) {
                // "Empty content" on its own is a wall. Whether the model ran out of room, was
                // stopped, or answered in a field we did not read are three different problems
                // with three different fixes, and the response says which.
                throw new IOException(
                        "Provider returned empty assistant content after " + maxAttempts
                                + " attempts (finish_reason=" + finishReason
                                + ", promptTokens=" + body.path("usage").path("prompt_tokens").asLong(0)
                                + ", completionTokens="
                                + body.path("usage").path("completion_tokens").asLong(0)
                                + ", format=" + (plainRecovery ? "text"
                                        : jsonSchemaSupported ? "json_schema" : "json_object")
                                + ", messageFields=" + fieldNames(message)
                                // A thinking model that spent the whole budget reasoning leaves
                                // the answer empty and the reasoning long. The field name alone
                                // did not say which of those happened; the size does.
                                + ", reasoningChars=" + reasoningLength(message)
                                + ", outputBudget=" + outputBudget + ")"
                );
            }
            JsonNode usage = body.path("usage");
            return new ModelResponse(
                    content,
                    usage.path("prompt_tokens").asLong(0),
                    usage.path("completion_tokens").asLong(0),
                    totalDurationNanos,
                    0,
                    finishReason,
                    structured && !plainRecovery
                            ? (jsonSchemaSupported ? "json_schema" : "json_object") : "text",
                    requestAttempts,
                    fallbackFrom,
                    schemaFailure == null ? "" : schemaFailure,
                    System.nanoTime() - startNanos
            );
        }
        throw new IOException("Provider response retry loop ended unexpectedly");
    }

    private TimedResponse send(
            List<ChatMessage> messages,
            boolean structured,
            boolean jsonSchema,
            boolean plainRecovery
    )
            throws IOException, InterruptedException {
        return send(messages, structured, jsonSchema, plainRecovery, false, maxOutputTokens);
    }

    private TimedResponse send(
            List<ChatMessage> messages,
            boolean structured,
            boolean jsonSchema,
            boolean plainRecovery,
            boolean thinkingRescue,
            int outputBudget
    )
            throws IOException, InterruptedException {
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("model", model);
        payload.put("stream", false);
        payload.put("temperature", 0);
        payload.put("max_tokens", outputBudget);
        if (structured && jsonSchema) {
            payload.set("response_format", AgentResponseSchema.openAiResponseFormat(objectMapper));
        } else if (structured) {
            payload.putObject("response_format").put("type", "json_object");
        }
        if (reasoningGuard.thinkingTokenBudget() > 0) {
            payload.put("thinking_token_budget", reasoningGuard.thinkingTokenBudget());
        }
        if (reasoningGuard.stopRepetition()) {
            payload.putObject("repetition_detection")
                    .put("min_pattern_size", ReasoningGuard.REPETITION_MIN_PATTERN)
                    .put("max_pattern_size", ReasoningGuard.REPETITION_MAX_PATTERN)
                    .put("min_count", ReasoningGuard.REPETITION_MIN_COUNT);
        }
        if (thinkingRescue) {
            payload.putObject("chat_template_kwargs").put("enable_thinking", false);
        }
        if (deepSeekThinking) {
            payload.putObject("thinking").put("type", "enabled");
            payload.put("reasoning_effort", "high");
        }

        ArrayNode messageArray = payload.putArray("messages");
        for (ChatMessage message : messages) {
            ObjectNode sent = messageArray.addObject().put("role", message.role());
            ImageAttachments.writeContent(
                    sent, message.role(), message.content(), ImageAttachments.defaultStore());
        }
        if (plainRecovery) {
            messageArray.addObject()
                    .put("role", "user")
                    .put("content", "The provider returned empty structured responses. Reply now with "
                            + "one compact valid JSON object containing thought, toolCalls, and finalAnswer. "
                            + "Do not use Markdown fences.");
        }
        if (thinkingRescue) {
            // Appended, not inserted: everything before it is the request the server has cached.
            messageArray.addObject()
                    .put("role", "user")
                    .put("content", "You thought in a circle and never answered. Stop thinking "
                            + "and act now: reply at once with the JSON object - call the tool you "
                            + "need, or give the final answer.");
        }

        HttpRequest.Builder requestBuilder = HttpRequest.newBuilder(endpoint)
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        if (apiKey != null && !apiKey.isBlank()) {
            requestBuilder.header("Authorization", "Bearer " + apiKey);
        }

        HttpRequest request = requestBuilder
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                .build();
        long started = System.nanoTime();
        HttpResponse<String> response = sendWithRetry(request, started);
        return new TimedResponse(response, System.nanoTime() - started);
    }

    /**
     * A rate limit or a bad gateway is not an answer, and this had no retry at all: one 429 from
     * OpenRouter ended the turn, while the same failure against Ollama was retried four times.
     * Nothing has been streamed at this point, so sending the request again is safe.
     *
     * <p>Only 429 and 5xx are retried. A 400 or 422 is the provider saying it dislikes the request
     * itself, which is how the structured-output fallback finds out to stop asking for a schema -
     * repeating it would only spend the same rejection three more times.
     */
    private HttpResponse<String> sendWithRetry(HttpRequest request, long startNanos)
            throws IOException, InterruptedException {
        long backoffMillis = RETRY_BACKOFF_MILLIS;
        for (int attempt = 1; ; attempt++) {
            boolean lastAttempt = attempt >= MAX_TRANSPORT_ATTEMPTS;
            long waitMillis = backoffMillis;
            try {
                HttpResponse<String> response =
                        httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                RateLimitSignals.record(response.statusCode());
                if (!retryable(response.statusCode()) || lastAttempt) return response;
                // The server knows when it will have room; guessing shorter only spends an attempt.
                long asked = !RateLimitSignals.honorRetryAfter() ? -1
                        : retryAfterMillis(response.headers().firstValue("Retry-After").orElse(null));
                if (asked >= 0) waitMillis = Math.min(asked, MAX_RETRY_AFTER_MILLIS);
            } catch (IOException e) {
                if (lastAttempt) {
                    throw new IOException(
                            "Provider request failed after " + attempt + " attempts over "
                                    + ((System.nanoTime() - startNanos) / 1_000_000_000L)
                                    + "s: " + e.getMessage(), e);
                }
            }
            Thread.sleep(waitMillis);
            backoffMillis *= 2;
        }
    }

    /**
     * Retry-After as milliseconds, or -1 when absent or unreadable. It is either a number of
     * seconds or an HTTP date.
     */
    static long retryAfterMillis(String value) {
        if (value == null || value.isBlank()) return -1;
        String v = value.trim();
        try {
            return Math.max(0, (long) (Double.parseDouble(v) * 1000));
        } catch (NumberFormatException ignored) {
            // not seconds; try a date
        }
        try {
            java.time.ZonedDateTime when = java.time.ZonedDateTime.parse(
                    v, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME);
            return Math.max(0, Duration.between(java.time.Instant.now(), when.toInstant()).toMillis());
        } catch (java.time.format.DateTimeParseException e) {
            return -1;
        }
    }

    /** Transient on the server side: worth sending the same request again. */
    private static boolean retryable(int statusCode) {
        return statusCode / 100 == 5 || statusCode == 429;
    }

    private record TimedResponse(HttpResponse<String> response, long durationNanos) {
    }

    private static boolean schemaUnsupported(HttpResponse<String> response) {
        if (response.statusCode() != 400 && response.statusCode() != 422) return false;
        String body = response.body() == null ? "" : response.body().toLowerCase(Locale.ROOT);
        boolean namesSchema = body.contains("json_schema")
                || (body.contains("response_format") && body.contains("schema"))
                || (body.contains("response_format") && body.contains("type"))
                || body.contains("structured output");
        boolean saysUnsupported = body.contains("unsupported")
                || body.contains("not supported")
                || body.contains("does not support")
                || body.contains("unknown type")
                || body.contains("invalid")
                || body.contains("unavailable")
                || body.contains("must be one of")
                || body.contains("not allowed");
        return namesSchema && saysUnsupported;
    }

    private static boolean responseFormatUnsupported(HttpResponse<String> response) {
        if (response.statusCode() != 400 && response.statusCode() != 422) return false;
        String body = response.body() == null ? "" : response.body().toLowerCase(Locale.ROOT);
        return body.contains("response_format") && (body.contains("unsupported")
                || body.contains("not supported") || body.contains("unavailable")
                || body.contains("prompt must contain") || body.contains("not allowed"));
    }

    /** Stopped by a limit or a repetition check rather than by finishing. */
    private static boolean looped(String finishReason) {
        return "length".equals(finishReason) || "repetition".equals(finishReason);
    }

    /**
     * The server ended the thinking at thinking_token_budget and the model, cut off mid-thought,
     * ended its turn there: finish_reason=stop with no answer. Asked again it does the same.
     */
    private boolean budgetSpent(String finishReason) {
        return "stop".equals(finishReason) && reasoningGuard.thinkingTokenBudget() > 0;
    }

    /** How much the model thought, for the two providers that report it under either name. */
    private static int reasoningLength(JsonNode message) {
        for (String field : new String[]{"reasoning_content", "reasoning"}) {
            JsonNode node = message.path(field);
            if (node.isTextual()) return node.textValue().length();
        }
        return 0;
    }

    private static String responseContent(JsonNode content) throws IOException {
        if (content == null || content.isNull()) {
            return "";
        }
        if (content != null && content.isTextual()) {
            return content.textValue();
        }
        if (content != null && content.isArray()) {
            StringBuilder text = new StringBuilder();
            StringBuilder typesSeen = new StringBuilder();
            for (JsonNode block : content) {
                String type = block.path("type").asText("");
                // output_text is what a newer OpenAI-shaped API calls the same thing. An unknown
                // type used to be skipped in silence, so a provider that renamed its block left an
                // empty string and an error about empty content, naming nothing that would explain
                // it.
                if (type.equals("output") || type.equals("text") || type.equals("output_text")) {
                    text.append(block.path("text").asText(""));
                } else if (!type.isEmpty()) {
                    if (!typesSeen.isEmpty()) typesSeen.append(", ");
                    typesSeen.append(type);
                }
            }
            if (text.isEmpty() && !typesSeen.isEmpty()) {
                throw new IOException("Provider returned only content blocks this client does not "
                        + "read: " + typesSeen);
            }
            return text.toString();
        }
        throw new IOException("Provider assistant content is neither text nor typed blocks");
    }

    private static String safeError(String body) {
        if (body == null) {
            return "";
        }
        return body.length() <= 2_000 ? body : body.substring(0, 2_000) + "[truncated]";
    }

    /** Which keys the message actually carried, so "empty" can be told from "somewhere else". */
    static String fieldNames(JsonNode message) {
        if (message == null || !message.isObject()) return "none";
        List<String> names = new ArrayList<>();
        message.fieldNames().forEachRemaining(names::add);
        return names.isEmpty() ? "none" : String.join(",", names);
    }
}
