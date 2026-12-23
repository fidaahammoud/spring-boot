package pl.piomin.services.order.controller;

import java.util.List;

import jakarta.validation.Valid;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import pl.piomin.services.order.model.Order;
import pl.piomin.services.order.model.OrderRequest;
import pl.piomin.services.order.service.OrderService;

@RestController
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    /** Prices the order and decides ACCEPTED (an account can pay) or REJECTED. */
    @PostMapping("/")
    public Order prepare(@Valid @RequestBody OrderRequest request) {
        return orderService.create(request);
    }

    /** Pays an ACCEPTED order (withdrawal on account-service) and marks it DONE. */
    @PutMapping("/{id}")
    public Order accept(@PathVariable Long id) {
        return orderService.accept(id);
    }

    /** Every order, newest first. */
    @GetMapping("/")
    public List<Order> findAll() {
        return orderService.findAll();
    }

    @GetMapping("/{id}")
    public Order findById(@PathVariable Long id) {
        return orderService.findById(id);
    }

}
