package com.sentinel.llm;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

/**
 * Records model responses to files and replays them, so behavioural tests and evals run in CI
 * deterministically and for free. A response is keyed by a hash of the request (model, messages,
 * tool calls and results, offered tools), with UUIDs normalized because plan ids are random.
 * Replaying a request that was never recorded fails loudly rather than guessing.
 */
public class RecordReplayChatModel implements ChatModel {

    public enum Mode { RECORD, REPLAY }

    /** One recorded response. */
    public record Recording(String key, String model, String text, List<ToolCall> toolCalls, int promptTokens,
                            int completionTokens, String request) {
        public record ToolCall(String id, String name, String arguments) {
        }
    }

    private static final Pattern UUID = Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private final Mode mode;
    private final ChatModel delegate;
    private final Path dir;
    private final ObjectMapper mapper;

    public RecordReplayChatModel(Mode mode, ChatModel delegate, Path dir, ObjectMapper mapper) {
        if (mode == Mode.RECORD && delegate == null) {
            throw new IllegalArgumentException("recording needs a real model to record");
        }
        this.mode = mode;
        this.delegate = delegate;
        this.dir = dir;
        this.mapper = mapper;
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        String key = key(prompt);
        Path file = dir.resolve(key + ".json");
        if (mode == Mode.REPLAY) {
            if (!Files.exists(file)) {
                if (Boolean.getBoolean("sentinel.replay.debug")) {
                    System.err.println("MISSING REQUEST " + key + ":\n" + canonical(prompt));
                }
                throw new IllegalStateException("no recording for request " + key + " in " + dir
                        + "; re-record with the live eval (EVAL_MODE=record)");
            }
            return toResponse(read(file));
        }
        ChatResponse response = delegate.call(prompt);
        write(file, toRecording(key, response, canonical(prompt)));
        return response;
    }

    /** The recording key of a request. */
    public static String key(Prompt prompt) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical(prompt).getBytes(StandardCharsets.UTF_8)), 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The normalized request text the key is computed from; stored with each recording for review. */
    public static String canonical(Prompt prompt) {
        StringBuilder canonical = new StringBuilder();
        if (prompt.getOptions() != null) {
            canonical.append("model=").append(prompt.getOptions().getModel()).append('\n');
        }
        if (prompt.getOptions() instanceof ToolCallingChatOptions tools && tools.getToolCallbacks() != null) {
            canonical.append("tools=").append(tools.getToolCallbacks().stream().map(t -> t.getToolDefinition().name())
                    .sorted().toList()).append('\n');
        }
        for (Message m : prompt.getInstructions()) {
            canonical.append(m.getMessageType()).append(':').append(m.getText() == null ? "" : m.getText()).append('\n');
            if (m instanceof AssistantMessage a && a.hasToolCalls()) {
                a.getToolCalls().forEach(c -> canonical.append("call ").append(c.name()).append(' ').append(c.arguments()).append('\n'));
            }
            if (m instanceof ToolResponseMessage t) {
                t.getResponses().forEach(r -> canonical.append("result ").append(r.name()).append(' ').append(r.responseData()).append('\n'));
            }
        }
        return UUID.matcher(canonical).replaceAll("<uuid>");
    }

    private static Recording toRecording(String key, ChatResponse response, String request) {
        AssistantMessage out = response.getResult().getOutput();
        var usage = response.getMetadata() == null ? null : response.getMetadata().getUsage();
        return new Recording(key, response.getMetadata() == null ? null : response.getMetadata().getModel(), out.getText(),
                out.getToolCalls().stream().map(c -> new Recording.ToolCall(c.id(), c.name(), c.arguments())).toList(),
                usage == null || usage.getPromptTokens() == null ? 0 : usage.getPromptTokens(),
                usage == null || usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens(), request);
    }

    private static ChatResponse toResponse(Recording r) {
        AssistantMessage message = AssistantMessage.builder().content(r.text())
                .toolCalls(r.toolCalls().stream().map(c -> new AssistantMessage.ToolCall(c.id(), "function", c.name(), c.arguments())).toList())
                .build();
        return new ChatResponse(List.of(new Generation(message)), ChatResponseMetadata.builder()
                .model(r.model() == null ? "" : r.model()).usage(new DefaultUsage(r.promptTokens(), r.completionTokens())).build());
    }

    private Recording read(Path file) {
        try {
            return mapper.readValue(Files.readString(file), Recording.class);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void write(Path file, Recording recording) {
        try {
            Files.createDirectories(dir);
            Files.writeString(file, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(recording));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
