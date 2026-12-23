package com.tomato.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tomato.auth.AuthPrincipal;
import com.tomato.common.ApiException;
import com.tomato.common.security.Role;
import com.tomato.config.AppProperties;
import com.tomato.support.LlmClient.Reply;
import com.tomato.support.LlmClient.ToolCall;
import com.tomato.support.SupportDtos.ChatReply;
import com.tomato.support.SupportDtos.ChatRequest;
import com.tomato.support.SupportDtos.HistoryEntry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * Validation and loop-safety of the support service with the provider and tools
 * mocked out — no network, no Spring context.
 */
class SupportServiceTest {

    private LlmClient llm;
    private SupportTools tools;
    private SupportService service;
    private final AuthPrincipal customer = new AuthPrincipal(UUID.randomUUID(),
            "user@tomato.test", Role.CUSTOMER, "jti-1");

    @BeforeEach
    void setUp() {
        llm = mock(LlmClient.class);
        tools = mock(SupportTools.class);
        // Blank provider configuration: the shipped default.
        AppProperties properties = new AppProperties(null, null, null, null, null, null,
                new AppProperties.Llm("", "", "", 20), null, null);
        service = new SupportService(llm, tools, properties);
    }

    @Test
    void unconfiguredProviderIsRejectedWith503InsteadOfAFabricatedAnswer() {
        assertThatThrownBy(() -> service.chat(customer, request("Hello", null)))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(ex.getMessage()).contains("not configured");
                });
        verify(llm, times(0)).chat(anyList(), anyList());
    }

    @Test
    void emptyMessageIsRejectedWith400() {
        assertThatThrownBy(() -> service.chat(customer, request("   ", null)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void oversizedMessageIsRejectedWith400() {
        assertThatThrownBy(() -> service.chat(customer,
                request("x".repeat(SupportService.MAX_MESSAGE_CHARS + 1), null)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void nonConversationalHistoryRolesAreRejectedWith400() {
        List<HistoryEntry> history = List.of(new HistoryEntry("tool", "sneaky"));
        assertThatThrownBy(() -> service.chat(customer, request("Hi", history)))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(ex.getMessage()).contains("user");
                });
    }

    @Test
    void oversizedHistoryIsRejectedWith400() {
        List<HistoryEntry> history = java.util.stream.IntStream
                .range(0, SupportService.MAX_HISTORY_ENTRIES + 1)
                .mapToObj(i -> new HistoryEntry("user", "turn " + i))
                .toList();
        assertThatThrownBy(() -> service.chat(customer, request("Hi", history)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void happyPathReturnsGroundedReplyWithTheToolsItUsed() {
        when(llm.isConfigured()).thenReturn(true);
        when(llm.model()).thenReturn("test-model");
        ToolCall call = new ToolCall("call_1", "get_order", "{\"orderId\":\"o-1\"}");
        when(llm.chat(anyList(), anyList()))
                .thenReturn(new Reply(null, List.of(call)))
                .thenReturn(new Reply("  Your order is PLACED.  ", List.of()));
        when(tools.execute(any(), eq("get_order"), any()))
                .thenReturn("{\"id\":\"o-1\",\"status\":\"PLACED\"}");

        ChatReply reply = service.chat(customer, request("Where is my order?", null));

        assertThat(reply.reply()).isEqualTo("Your order is PLACED.");
        assertThat(reply.toolsUsed()).containsExactly("get_order");
        assertThat(reply.model()).isEqualTo("test-model");
        // The tool result went back to the model, not just to the caller.
        verify(tools).execute(customer, "get_order", "{\"orderId\":\"o-1\"}");
    }

    @Test
    void endlessToolRequestsAreCutOffWith502() {
        when(llm.isConfigured()).thenReturn(true);
        when(llm.chat(anyList(), anyList()))
                .thenAnswer(invocation -> new Reply(null,
                        List.of(new ToolCall("call_n", "get_order", "{}"))));
        when(tools.execute(any(), any(), any())).thenReturn("{}");

        assertThatThrownBy(() -> service.chat(customer, request("Loop", null)))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(ex.getMessage()).contains("tools");
                });
        verify(llm, times(SupportService.MAX_TOOL_ROUNDS)).chat(anyList(), anyList());
    }

    @Test
    void emptyFinalAnswerIsRejectedWith502() {
        when(llm.isConfigured()).thenReturn(true);
        when(llm.chat(anyList(), anyList())).thenReturn(new Reply("   ", List.of()));

        assertThatThrownBy(() -> service.chat(customer, request("Hi", null)))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    @Test
    void toolErrorsReachTheModelAsDataNotAsThrownExceptions() {
        when(llm.isConfigured()).thenReturn(true);
        when(llm.model()).thenReturn("test-model");
        ToolCall call = new ToolCall("call_1", "get_order", "{\"orderId\":\"foreign\"}");
        when(llm.chat(anyList(), anyList()))
                .thenReturn(new Reply(null, List.of(call)))
                .thenReturn(new Reply("I cannot access that order.", List.of()));
        when(tools.execute(any(), eq("get_order"), any()))
                .thenReturn("{\"error\":{\"code\":\"forbidden\",\"message\":\"no access\"}}");

        ChatReply reply = service.chat(customer, request("Check it", null));

        assertThat(reply.reply()).isEqualTo("I cannot access that order.");
        assertThat(reply.toolsUsed()).containsExactly("get_order");
    }

    private static ChatRequest request(String message, List<HistoryEntry> history) {
        return new ChatRequest(message, history == null ? List.of() : history);
    }
}
