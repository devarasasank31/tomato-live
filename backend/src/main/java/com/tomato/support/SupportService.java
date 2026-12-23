package com.tomato.support;

import com.tomato.auth.AuthPrincipal;
import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import com.tomato.support.SupportDtos.ChatReply;
import com.tomato.support.SupportDtos.ChatRequest;
import com.tomato.support.SupportDtos.HistoryEntry;
import com.tomato.support.LlmClient.Reply;
import com.tomato.support.LlmClient.ToolCall;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Grounded tool-calling loop for customer support.
 *
 * <p>The model never answers from memory: every claim about an order, ETA or rider
 * must come back through {@link SupportTools}, which runs the same visibility
 * checks as the REST API for the calling user. When the provider is unconfigured,
 * unreachable, misbehaving or loops on tools, the caller gets an explicit error —
 * never a plausible-looking fabrication.
 */
@Service
public class SupportService {

    static final int MAX_TOOL_ROUNDS = 4;
    static final int MAX_MESSAGE_CHARS = 2000;
    static final int MAX_HISTORY_ENTRIES = 10;
    static final int MAX_HISTORY_CHARS = 4000;

    private static final String SYSTEM_PROMPT = """
            You are the support assistant for Tomato Live, a food delivery service.
            You MUST call the provided tools to look up real data before making any
            claim about an order, an ETA or a rider. Never invent statuses, times,
            prices or positions. If a tool returns an error, say plainly that you
            cannot access that information and suggest the user contact support.
            Answers must be short, concrete and in the language of the user's message.
            """;

    private final LlmClient llm;
    private final SupportTools tools;
    private final AppProperties properties;

    public SupportService(LlmClient llm, SupportTools tools, AppProperties properties) {
        this.llm = llm;
        this.tools = tools;
        this.properties = properties;
    }

    public ChatReply chat(AuthPrincipal principal, ChatRequest request) {
        validate(request);
        if (!llm.isConfigured()) {
            throw ApiException.serviceUnavailable(
                    "AI support is not configured on this deployment");
        }

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", SYSTEM_PROMPT + "\nCaller: role="
                + principal.role() + ", userId=" + principal.userId()));
        if (request.history() != null) {
            for (HistoryEntry entry : request.history()) {
                messages.add(Map.of("role", entry.role(), "content", entry.content()));
            }
        }
        messages.add(Map.of("role", "user", "content", request.message()));

        List<String> toolsUsed = new ArrayList<>();
        for (int round = 0; round < MAX_TOOL_ROUNDS; round++) {
            Reply reply = llm.chat(messages, tools.schemas());
            if (reply.toolCalls().isEmpty()) {
                String content = reply.content();
                if (content == null || content.isBlank()) {
                    throw ApiException.badGateway(
                            "AI provider returned an empty answer without tool calls");
                }
                return new ChatReply(content.trim(), List.copyOf(toolsUsed), llm.model());
            }

            Map<String, Object> assistantTurn = new LinkedHashMap<>();
            assistantTurn.put("role", "assistant");
            assistantTurn.put("content", reply.content());
            assistantTurn.put("tool_calls", reply.toolCalls().stream().map(call -> Map.of(
                    "id", call.id(),
                    "type", "function",
                    "function", Map.of("name", call.name(),
                            "arguments", call.arguments() == null ? "{}" : call.arguments())))
                    .toList());
            messages.add(assistantTurn);

            for (ToolCall call : reply.toolCalls()) {
                toolsUsed.add(call.name());
                Map<String, Object> toolResult = new LinkedHashMap<>();
                toolResult.put("role", "tool");
                toolResult.put("tool_call_id", call.id());
                toolResult.put("content",
                        tools.execute(principal, call.name(), call.arguments()));
                messages.add(toolResult);
            }
        }
        throw ApiException.badGateway(
                "AI provider kept requesting tools without producing an answer");
    }

    private static void validate(ChatRequest request) {
        if (request == null || request.message() == null
                || request.message().isBlank()) {
            throw ApiException.badRequest("message must not be empty");
        }
        String message = request.message().trim();
        if (message.length() > MAX_MESSAGE_CHARS) {
            throw ApiException.badRequest("message must be at most "
                    + MAX_MESSAGE_CHARS + " characters");
        }
        if (request.history() == null) {
            return;
        }
        if (request.history().size() > MAX_HISTORY_ENTRIES) {
            throw ApiException.badRequest("history must contain at most "
                    + MAX_HISTORY_ENTRIES + " entries");
        }
        for (HistoryEntry entry : request.history()) {
            if (entry == null || entry.content() == null) {
                throw ApiException.badRequest("history entries must have content");
            }
            String role = entry.role() == null
                    ? ""
                    : entry.role().toLowerCase(Locale.ROOT);
            if (!role.equals("user") && !role.equals("assistant")) {
                throw ApiException.badRequest(
                        "history roles must be 'user' or 'assistant'");
            }
            if (entry.content().length() > MAX_HISTORY_CHARS) {
                throw ApiException.badRequest("history entries must be at most "
                        + MAX_HISTORY_CHARS + " characters");
            }
        }
    }
}
