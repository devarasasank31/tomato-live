package com.tomato.support;

import java.util.List;

/** Wire types for the AI support endpoint. */
public final class SupportDtos {

    private SupportDtos() {}

    /**
     * @param message the user's question (1..2000 chars)
     * @param history prior turns of this conversation, oldest first (optional,
     *                capped at 10 entries; only user/assistant roles accepted)
     */
    public record ChatRequest(String message, List<HistoryEntry> history) {}

    public record HistoryEntry(String role, String content) {}

    /**
     * @param reply     the model's final answer
     * @param toolsUsed tool names executed, in order — the client can show what
     *                  the answer was actually grounded in
     * @param model     the configured model that produced the reply
     */
    public record ChatReply(String reply, List<String> toolsUsed, String model) {}
}
