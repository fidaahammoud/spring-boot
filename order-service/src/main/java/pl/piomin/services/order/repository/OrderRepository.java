package pl.piomin.services.order.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import pl.piomin.services.order.model.Order;
import pl.piomin.services.order.model.OrderStatus;

public interface OrderRepository extends JpaRepository<Order, Long> {

    /** Number of orders of a customer in a given status (loyalty discount: completed orders). */
    long countByCustomerIdAndStatus(Long customerId, OrderStatus status);

    /**
     * Compare-and-set of the status: changes it only if it is still {@code from}, in one atomic
     * UPDATE. Returns 1 if the order moved to {@code to}, 0 otherwise (unknown id or other status).
     * Two concurrent requests can therefore never both start paying the same order.
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Order o set o.status = :to where o.id = :id and o.status = :from")
    int changeStatus(@Param("id") Long id, @Param("from") OrderStatus from, @Param("to") OrderStatus to);

}
