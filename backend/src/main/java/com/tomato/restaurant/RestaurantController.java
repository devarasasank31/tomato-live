package com.tomato.restaurant;

import com.tomato.auth.JwtAuthFilter;
import com.tomato.common.ApiException;
import com.tomato.common.security.Role;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/restaurants")
@Tag(name = "Restaurants", description = "Restaurant catalogue and menu management")
@SecurityRequirement(name = "bearerAuth")
public class RestaurantController {

    public record RestaurantView(String id, String name, String address, double lat, double lng,
                                 String status) {}

    public record MenuView(String id, String name, long price, boolean available) {}

    public record CreateMenuRequest(
            @NotBlank @Size(max = 160) String name,
            @NotNull @Min(0) Long price) {}

    private final RestaurantRepository restaurantRepository;
    private final MenuItemRepository menuItemRepository;

    public RestaurantController(RestaurantRepository restaurantRepository,
                                MenuItemRepository menuItemRepository) {
        this.restaurantRepository = restaurantRepository;
        this.menuItemRepository = menuItemRepository;
    }

    @GetMapping
    @Transactional(readOnly = true)
    @Operation(summary = "List restaurants")
    public List<RestaurantView> list() {
        return restaurantRepository.findAll().stream()
                .map(r -> new RestaurantView(r.getId().toString(), r.getName(), r.getAddress(),
                        r.getLat(), r.getLng(), r.getStatus().name()))
                .toList();
    }

    @GetMapping("/{id}/menu")
    @Transactional(readOnly = true)
    @Operation(summary = "Menu of one restaurant")
    public List<MenuView> menu(@PathVariable UUID id) {
        if (!restaurantRepository.existsById(id)) {
            throw ApiException.notFound("Restaurant not found");
        }
        return menuItemRepository.findByRestaurantIdOrderByCreatedAtAsc(id).stream()
                .map(m -> new MenuView(m.getId().toString(), m.getName(), m.getPriceCents(),
                        m.isAvailable()))
                .toList();
    }

    @PostMapping("/menu")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    @Operation(summary = "Add a menu item to the caller's own restaurant")
    public MenuView createMenuItem(@Valid @RequestBody CreateMenuRequest request) {
        var principal = JwtAuthFilter.principal();
        if (principal.role() != Role.RESTAURANT) {
            throw ApiException.forbidden("Only restaurant accounts can manage menus");
        }
        Restaurant restaurant = restaurantRepository.findByUserId(principal.userId())
                .orElseThrow(() -> ApiException.forbidden("Restaurant profile not found"));
        MenuItem item = menuItemRepository.save(
                new MenuItem(restaurant.getId(), request.name().trim(), request.price()));
        return new MenuView(item.getId().toString(), item.getName(), item.getPriceCents(),
                item.isAvailable());
    }
}
