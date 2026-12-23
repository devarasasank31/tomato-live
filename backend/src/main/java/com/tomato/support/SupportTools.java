package com.tomato.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tomato.auth.AuthPrincipal;
import com.tomato.common.ApiException;
import com.tomato.common.security.Role;
import com.tomato.order.OrderService;
import com.tomato.order.OrderStatus;
import com.tomato.order.OrderViews.OrderView;
import com.tomato.rider.RiderRedisKeys;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * The support model's only source of truth. Every tool runs the same
 * visibility-checked service calls the REST API uses, so the model can never see
 * more than the caller could fetch themselves; failures are returned to the model
 * as structured error JSON instead of leaking or inventing data.
 */
@Component
public class SupportTools {

    private final OrderService orderService;
    private final StringRedisTemplate redis;
    private final ObjectMapper mapper;

    public SupportTools(OrderService orderService, StringRedisTemplate redis,
                        ObjectMapper mapper) {
        this.orderService = orderService;
        this.redis = redis;
        this.mapper = mapper;
    }

    /** OpenAI-style function schemas for the five grounded tools. */
    public List<Map<String, Object>> schemas() {
        List<Map<String, Object>> tools = new ArrayList<>();
        tools.add(function("get_order",
                "Fetch one order the caller is allowed to see, with its full status, "
                        + "payment state, ETA and timeline. Use this before answering "
                        + "anything about a specific order.",
                Map.of("orderId", stringProp("UUID of the order"))));
        tools.add(function("list_orders",
                "List the orders visible to the caller (their own orders, their "
                        + "restaurant's orders, or all orders for admins).",
                Map.of("status", optionalStringProp(
                        "Optional status filter: PLACED, ACCEPTED, READY, PICKED_UP, "
                                + "DELIVERED or CANCELLED"))));
        tools.add(function("get_eta",
                "Fetch the current stored ETA for an order: remaining seconds, "
                        + "remaining road distance and status.",
                Map.of("orderId", stringProp("UUID of the order"))));
        tools.add(function("get_rider_position",
                "Fetch the live GPS position of the rider assigned to an order, or "
                        + "report that no rider is assigned yet.",
                Map.of("orderId", stringProp("UUID of the order"))));
        tools.add(function("cancellation_options",
                "Explain whether the caller can cancel a specific order right now "
                        + "and why, based on the order's current status and the "
                        + "caller's role.",
                Map.of("orderId", stringProp("UUID of the order"))));
        return tools;
    }

    /**
     * Executes one tool call and returns the JSON string handed back to the model.
     * Expected failures (bad arguments, missing access, no rider yet) become error
     * JSON so the model can explain them honestly instead of guessing.
     */
    public String execute(AuthPrincipal principal, String name, String arguments) {
        try {
            JsonNode args = (arguments == null || arguments.isBlank())
                    ? mapper.createObjectNode()
                    : mapper.readTree(arguments);
            return switch (name) {
                case "get_order" -> mapper.writeValueAsString(
                        orderService.get(principal, requireOrder(args)));
                case "list_orders" -> {
                    String status = optionalText(args, "status");
                    yield mapper.writeValueAsString(
                            orderService.list(principal, status));
                }
                case "get_eta" -> etaJson(principal, requireOrder(args));
                case "get_rider_position" -> riderPositionJson(principal,
                        requireOrder(args));
                case "cancellation_options" -> cancellationJson(principal,
                        requireOrder(args));
                default -> errorJson("unknown_tool", "Unknown tool: " + name);
            };
        } catch (ApiException ex) {
            return errorJson(ex.getCode(), ex.getMessage());
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return errorJson("bad_arguments",
                    "The tool arguments were not valid JSON: " + ex.getOriginalMessage());
        } catch (RuntimeException ex) {
            // Unexpected failure: give the model a plain failure to relay, never
            // stack traces or SQL text.
            return errorJson("tool_failed", "The lookup failed unexpectedly");
        }
    }

    // ---------------------------------------------------------------- tools

    private String etaJson(AuthPrincipal principal, UUID orderId) {
        OrderView view = orderService.get(principal, orderId);
        ObjectNode node = mapper.createObjectNode();
        node.put("orderId", view.id());
        node.put("status", view.status());
        node.put("etaSeconds", view.etaSeconds());
        node.put("etaDistanceMeters", view.etaDistanceMeters());
        return node.toString();
    }

    private String riderPositionJson(AuthPrincipal principal, UUID orderId) {
        OrderView view = orderService.get(principal, orderId);
        ObjectNode node = mapper.createObjectNode();
        node.put("orderId", view.id());
        if (view.assignedRiderId() == null) {
            node.put("assigned", false);
            return node.toString();
        }
        UUID riderId = UUID.fromString(view.assignedRiderId());
        node.put("assigned", true);
        List<Point> points = redis.opsForGeo().position(RiderRedisKeys.GEO,
                riderId.toString());
        if (points == null || points.isEmpty() || points.get(0) == null) {
            node.put("positionKnown", false);
            return node.toString();
        }
        Point point = points.get(0);
        node.put("positionKnown", true);
        node.put("lat", point.getY());
        node.put("lng", point.getX());
        String presence = redis.opsForValue().get(RiderRedisKeys.presence(riderId));
        if (presence == null) {
            node.put("online", false);
            return node.toString();
        }
        node.put("online", true);
        int lastComma = presence.lastIndexOf(',');
        if (lastComma >= 0) {
            try {
                long lastPing = Long.parseLong(presence.substring(lastComma + 1));
                node.put("lastPingAgeSeconds",
                        Math.max(0, (Instant.now().toEpochMilli() - lastPing) / 1000));
            } catch (NumberFormatException ignored) {
                node.putNull("lastPingAgeSeconds");
            }
        }
        return node.toString();
    }

    private String cancellationJson(AuthPrincipal principal, UUID orderId) {
        OrderView view = orderService.get(principal, orderId);
        OrderStatus status;
        try {
            status = OrderStatus.valueOf(view.status());
        } catch (IllegalArgumentException ex) {
            return errorJson("unknown_status", "Unknown order status: " + view.status());
        }
        ObjectNode node = mapper.createObjectNode();
        node.put("orderId", view.id());
        node.put("status", view.status());
        boolean canCancel = switch (principal.role()) {
            // Mirrors the API rule: customers may only cancel before acceptance.
            case CUSTOMER -> status == OrderStatus.PLACED;
            case RESTAURANT -> status.canTransitionTo(OrderStatus.CANCELLED);
            case ADMIN -> status.canTransitionTo(OrderStatus.CANCELLED);
            case RIDER -> false;
        };
        node.put("canCancel", canCancel);
        node.put("reason", canCancel
                ? "Cancellation is allowed from status " + status + "."
                : switch (principal.role()) {
                    case CUSTOMER -> "Customers can only cancel while the order is "
                            + "PLACED; this order is " + status + ".";
                    case RIDER -> "Riders cannot cancel orders; the restaurant or "
                            + "support must handle it.";
                    default -> "The state machine does not allow CANCELLED from "
                            + status + ".";
                });
        return node.toString();
    }

    // ---------------------------------------------------------------- helpers

    private UUID requireOrder(JsonNode args) {
        String raw = optionalText(args, "orderId");
        if (raw == null) {
            throw ApiException.badRequest("orderId is required");
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("orderId is not a valid UUID: " + raw);
        }
    }

    private static String optionalText(JsonNode args, String field) {
        JsonNode value = args.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText("").trim();
        return text.isEmpty() ? null : text;
    }

    private static Map<String, Object> function(String name, String description,
                                                Map<String, Object> properties) {
        Map<String, Object> function = new LinkedHashMap<>();
        function.put("name", name);
        function.put("description", description);
        function.put("parameters", Map.of("type", "object", "properties", properties,
                "required", properties.keySet().contains("orderId")
                        ? List.of("orderId") : List.of()));
        return Map.of("type", "function", "function", function);
    }

    private static Map<String, Object> stringProp(String description) {
        return Map.of("type", "string", "description", description);
    }

    private static Map<String, Object> optionalStringProp(String description) {
        return Map.of("type", "string", "description", description);
    }

    private static String errorJson(String code, String message) {
        return "{\"error\":{\"code\":\"" + escape(code) + "\",\"message\":\""
                + escape(message) + "\"}}";
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r");
    }
}
