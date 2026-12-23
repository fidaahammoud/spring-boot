package pl.piomin.services.order.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import pl.piomin.services.order.model.CustomerType;

/**
 * Price reduction of an order, in whole percent:
 * <ul>
 *   <li>customer type: NEW 0 %, REGULAR 5 %, VIP 10 % (an unknown/missing type counts as NEW);</li>
 *   <li>loyalty: 1 % per previously <b>completed</b> (DONE) order of the customer, capped at
 *       {@code order.discount.max-loyalty-percent} (default 10).</li>
 * </ul>
 * Integer arithmetic (no floating point): {@code price = total * (100 - percent) / 100}, rounded
 * down as before.
 * <p>
 * Why only DONE orders and why a cap: counting every order (as before) let a customer raise the
 * discount by creating orders that are never paid or are rejected, and with no cap the discount
 * reached 100 % after 90-100 orders and then produced negative prices.
 */
@Component
public class DiscountPolicy {

    private final int maxLoyaltyPercent;

    public DiscountPolicy(@Value("${order.discount.max-loyalty-percent:10}") int maxLoyaltyPercent) {
        if (maxLoyaltyPercent < 0 || maxLoyaltyPercent > 90)
            throw new IllegalArgumentException("order.discount.max-loyalty-percent must be between 0 and 90");
        this.maxLoyaltyPercent = maxLoyaltyPercent;
    }

    public int discountPercent(CustomerType type, long completedOrders) {
        int typePercent = switch (type == null ? CustomerType.NEW : type) {
            case NEW -> 0;
            case REGULAR -> 5;
            case VIP -> 10;
        };
        return typePercent + (int) Math.min(Math.max(completedOrders, 0), maxLoyaltyPercent);
    }

    public int discountedPrice(int total, int discountPercent) {
        if (total < 0)
            throw new IllegalArgumentException("total must not be negative");
        return (int) ((long) total * (100 - discountPercent) / 100);
    }

}
