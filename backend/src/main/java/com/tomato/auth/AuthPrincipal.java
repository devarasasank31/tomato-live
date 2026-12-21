package com.tomato.auth;

import com.tomato.common.security.Role;
import java.util.UUID;

/** Authenticated caller extracted from a verified JWT. */
public record AuthPrincipal(UUID userId, String email, Role role, String jti) {}
