package com.tomato.support;

import com.tomato.auth.JwtAuthFilter;
import com.tomato.support.SupportDtos.ChatReply;
import com.tomato.support.SupportDtos.ChatRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/support")
@Tag(name = "Support", description = "AI support assistant with grounded tool calls")
@SecurityRequirement(name = "bearerAuth")
public class SupportController {

    private final SupportService supportService;

    public SupportController(SupportService supportService) {
        this.supportService = supportService;
    }

    @PostMapping("/messages")
    @Operation(summary = "Ask the support assistant; toolsUsed lists the grounded "
            + "lookups the answer was built from (503 when AI is not configured)")
    public ChatReply send(@Valid @RequestBody ChatRequest request) {
        return supportService.chat(JwtAuthFilter.principal(), request);
    }
}
