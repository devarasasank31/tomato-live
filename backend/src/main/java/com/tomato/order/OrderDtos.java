package com.tomato.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

public class OrderDtos {

    private OrderDtos() {}

    public record Destination(
            @NotNull Double lat,
            @NotNull Double lng,
            @NotBlank @Size(max = 255) String address) {}

    public record ItemRequest(
            @NotNull UUID menuItemId,
            @Min(1) @Max(20) int quantity) {}

    public record CreateOrderRequest(
            @NotNull UUID restaurantId,
            @NotEmpty @Valid List<ItemRequest> items,
            @NotNull @Valid Destination destination) {}

    public record StatusRequest(
            @NotBlank String status,
            @Size(max = 255) String reason) {}
}
