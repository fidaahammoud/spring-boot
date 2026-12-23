package pl.piomin.services.order.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import pl.piomin.services.order.model.CustomerType;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DiscountPolicyTest {

    private final DiscountPolicy policy = new DiscountPolicy(10);

    @ParameterizedTest
    @CsvSource({
            "NEW, 0, 0", "REGULAR, 0, 5", "VIP, 0, 10",
            "NEW, 3, 3", "REGULAR, 1, 6", "VIP, 7, 17",
            "NEW, 10, 10", "REGULAR, 11, 15", "VIP, 500, 20"   // loyalty capped at 10
    })
    void discountPercent(CustomerType type, long completedOrders, int expected) {
        assertEquals(expected, policy.discountPercent(type, completedOrders));
    }

    @Test
    void missingCustomerTypeCountsAsNew() {
        assertEquals(2, policy.discountPercent(null, 2));
    }

    @Test
    void negativeCountIsIgnored() {
        assertEquals(5, policy.discountPercent(CustomerType.REGULAR, -3));
    }

    @ParameterizedTest
    @CsvSource({
            "3000, 5, 2850",     // docs example: products 1 + 3 for a REGULAR customer
            "1000, 6, 940",      // double arithmetic gave 939 (0.05 + 0.01 = 0.060000000000000005)
            "800, 42, 464",      // double arithmetic gave 463
            "999, 10, 899",      // rounded down, as before
            "0, 20, 0",
            "2147483647, 0, 2147483647"   // no int overflow in total * (100 - percent)
    })
    void discountedPriceUsesExactIntegerArithmetic(int total, int percent, int expected) {
        assertEquals(expected, policy.discountedPrice(total, percent));
    }

    @Test
    void priceIsNeverNegativeWhateverTheNumberOfOrders() {
        int percent = policy.discountPercent(CustomerType.VIP, Long.MAX_VALUE);
        assertEquals(800, policy.discountedPrice(1000, percent));
    }

    @Test
    void capOutsideZeroToNinetyIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new DiscountPolicy(-1));
        assertThrows(IllegalArgumentException.class, () -> new DiscountPolicy(91));
    }
}
