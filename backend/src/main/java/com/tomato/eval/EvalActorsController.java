package com.tomato.eval;

import com.tomato.common.ApiException;
import com.tomato.config.AppProperties;
import com.tomato.eval.EvalActorsService.EvalActorsResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Evaluation actor bootstrap. The request and response shapes are fixed by the
 * brief and must not drift; the endpoint is only served when
 * {@code EVAL_ACTORS_ENABLED=true} and answers 404 otherwise so a production
 * deployment does not advertise an unauthenticated write path.
 */
@RestController
@RequestMapping("/api/eval")
@Tag(name = "Eval", description = "Evaluation actor bootstrap (EVAL_ACTORS_ENABLED only)")
public class EvalActorsController {

    public record Coordinates(
            @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
            @NotNull @DecimalMin("-180") @DecimalMax("180") Double lng) {}

    /** Exact request contract from the brief — no extra fields. */
    public record ActorsRequest(
            @Min(0) @Max(1000) int riders,
            @Min(0) @Max(1000) int restaurants,
            @Min(0) @Max(1000) int customers,
            @NotNull @Valid Coordinates near,
            @Min(1) @Max(10) int rider_capacity) {}

    private final AppProperties properties;
    private final EvalActorsService service;

    public EvalActorsController(AppProperties properties, EvalActorsService service) {
        this.properties = properties;
        this.service = service;
    }

    @PostMapping("/actors")
    @Operation(summary = "Create evaluation actors and return ready-to-use tokens "
            + "(404 unless EVAL_ACTORS_ENABLED=true)")
    public EvalActorsResponse provision(@Valid @RequestBody ActorsRequest request) {
        if (!properties.eval().actorsEnabled()) {
            throw ApiException.notFound("Not found");
        }
        return service.provision(request.riders(), request.restaurants(), request.customers(),
                request.near().lat(), request.near().lng(), request.rider_capacity());
    }
}
