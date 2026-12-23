package pl.piomin.services.order.model;

import java.util.List;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

/**
 * Body of {@code POST /}: only what the client decides. Other fields of {@link Order} sent by the
 * client (id, status, price, accountId) are ignored: order-service computes them.
 *
 * @param customerId the customer who orders
 * @param productIds the ordered products; an id may appear several times (quantity)
 */
public record OrderRequest(
        @NotNull Long customerId,
        @NotEmpty List<@NotNull Long> productIds) {
}
