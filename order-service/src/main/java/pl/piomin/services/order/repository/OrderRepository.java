package pl.piomin.services.order.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import pl.piomin.services.order.model.Order;

public interface OrderRepository extends JpaRepository<Order, Long> {

    int countByCustomerId(Long customerId);

}
