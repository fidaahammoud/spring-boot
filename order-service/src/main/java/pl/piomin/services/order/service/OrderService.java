package pl.piomin.services.order.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import feign.FeignException;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

import pl.piomin.services.order.client.AccountClient;
import pl.piomin.services.order.client.CustomerClient;
import pl.piomin.services.order.client.ProductClient;
import pl.piomin.services.order.event.OrderEventPublisher;
import pl.piomin.services.order.exception.InvalidOrderException;
import pl.piomin.services.order.exception.OrderNotFoundException;
import pl.piomin.services.order.exception.OrderStateException;
import pl.piomin.services.order.exception.PaymentFailedException;
import pl.piomin.services.order.exception.ServiceUnavailableException;
import pl.piomin.services.order.model.Account;
import pl.piomin.services.order.model.Customer;
import pl.piomin.services.order.model.Order;
import pl.piomin.services.order.model.OrderRequest;
import pl.piomin.services.order.model.OrderStatus;
import pl.piomin.services.order.model.Product;
import pl.piomin.services.order.repository.OrderRepository;
import pl.piomin.services.order.resilience.RequestNotSent;
import pl.piomin.services.order.resilience.ResilientCalls;
import tools.jackson.databind.ObjectMapper;

/**
 * Order workflow: {@code POST /} prices an order and chooses the account that will pay it
 * (ACCEPTED) or REJECTED; {@code PUT /{id}} pays an ACCEPTED order (PROCESSING, then DONE).
 * <p>
 * No database transaction is held during the calls to other services: the status column is the
 * synchronisation point (see {@link OrderRepository#changeStatus}).
 * <p>
 * Every call to another service goes through {@link ResilientCalls} (circuit breaker, bulkhead;
 * retry for the reads only, never for the withdrawal): see docs/resilience.md.
 */
@Service
public class OrderService {

    private static final Logger LOGGER = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository repository;
    private final AccountClient accountClient;
    private final CustomerClient customerClient;
    private final ProductClient productClient;
    private final OrderEventPublisher eventPublisher;
    private final DiscountPolicy discountPolicy;
    private final ResilientCalls resilientCalls;
    private final ObjectMapper mapper = new ObjectMapper();

    public OrderService(OrderRepository repository,
                        AccountClient accountClient,
                        CustomerClient customerClient,
                        ProductClient productClient,
                        OrderEventPublisher eventPublisher,
                        DiscountPolicy discountPolicy,
                        ResilientCalls resilientCalls) {
        this.repository = repository;
        this.accountClient = accountClient;
        this.customerClient = customerClient;
        this.productClient = productClient;
        this.eventPublisher = eventPublisher;
        this.discountPolicy = discountPolicy;
        this.resilientCalls = resilientCalls;
    }

    public List<Order> findAll() {
        return repository.findAll(Sort.by(Sort.Direction.DESC, "id"));
    }

    public Order findById(Long id) {
        return repository.findById(id).orElseThrow(() -> new OrderNotFoundException(id));
    }

    public Order create(OrderRequest request) {
        List<Long> productIds = List.copyOf(request.productIds());
        Map<Long, Product> products = findProducts(productIds);
        Customer customer = findCustomer(request.customerId());

        // Every occurrence of a product id is charged (an id listed twice = quantity 2).
        long total = productIds.stream().mapToLong(id -> products.get(id).getPrice()).sum();
        if (total > Integer.MAX_VALUE)
            throw new InvalidOrderException("Order total " + total + " is too large");

        long completedOrders = repository.countByCustomerIdAndStatus(customer.getId(), OrderStatus.DONE);
        int discountPercent = discountPolicy.discountPercent(customer.getType(), completedOrders);
        int price = discountPolicy.discountedPrice((int) total, discountPercent);
        LOGGER.info("Order priced: {}", mapper.writeValueAsString(Map.of(
                "customerId", customer.getId(), "total", total, "discountPercent", discountPercent, "price", price)));

        Order order = new Order();
        order.setCustomerId(customer.getId());
        order.setProductIds(new ArrayList<>(productIds));
        // The first account (lowest id) that can pay the whole price; balance == price is enough,
        // as account-service accepts withdrawing the whole balance.
        List<Account> accounts = customer.getAccounts() != null ? customer.getAccounts() : List.of();
        Optional<Account> account = accounts.stream().filter(a -> a.getBalance() >= price).findFirst();
        if (account.isPresent()) {
            order.setAccountId(account.get().getId());
            order.setStatus(OrderStatus.ACCEPTED);
            order.setPrice(price);
            LOGGER.info("Account found: {}", mapper.writeValueAsString(account.get()));
        } else {
            order.setStatus(OrderStatus.REJECTED);
            LOGGER.info("No account can pay {}: {}", price, mapper.writeValueAsString(accounts));
        }
        Order saved = repository.save(order);
        // Event-driven part (docs/broker.md): one order.created event per product, sent to RabbitMQ.
        // Never throws: if RabbitMQ is unavailable the error is logged and the order is still returned.
        eventPublisher.publishOrderCreated(saved);
        return saved;
    }

    /**
     * Pays an ACCEPTED order: ACCEPTED -> PROCESSING (atomic, so a second concurrent request gets
     * 409), withdrawal on account-service, then DONE. If account-service definitely did not withdraw
     * (it answered with an error, or could not be reached), the order goes back to ACCEPTED and can
     * be retried. If the outcome is unknown (timeout after the request was sent), the order stays
     * PROCESSING so it can never be paid twice; it must then be checked by an operator.
     * The withdrawal is never retried automatically; an open circuit or a full bulkhead means it
     * was not sent, so the order goes back to ACCEPTED.
     */
    public Order accept(Long id) {
        Order order = findById(id);
        if (repository.changeStatus(id, OrderStatus.ACCEPTED, OrderStatus.PROCESSING) == 0) {
            OrderStatus current = findById(id).getStatus();
            throw new OrderStateException("Order " + id + " cannot be accepted: its status is " + current
                    + " (only ACCEPTED orders can be accepted)");
        }
        LOGGER.info("Order found: {}", mapper.writeValueAsString(order));

        if (order.getPrice() > 0) {
            if (order.getAccountId() == null) {
                repository.changeStatus(id, OrderStatus.PROCESSING, OrderStatus.ACCEPTED);
                throw new OrderStateException("Order " + id + " has no paying account");
            }
            try {
                resilientCalls.once("account-service", () -> accountClient.withdraw(order.getAccountId(), order.getPrice()));
            } catch (FeignException e) {
                throw paymentFailure(order, e);
            } catch (CallNotPermittedException | BulkheadFullException e) {
                repository.changeStatus(id, OrderStatus.PROCESSING, OrderStatus.ACCEPTED);
                LOGGER.warn("Withdrawal not attempted for order {}, order back to ACCEPTED: {}", id, e.getMessage());
                throw unavailable("account-service", e);
            }
            LOGGER.info("Account modified: {}", mapper.writeValueAsString(
                    Map.of("accountId", order.getAccountId(), "price", order.getPrice())));
        }
        repository.changeStatus(id, OrderStatus.PROCESSING, OrderStatus.DONE);
        order.setStatus(OrderStatus.DONE);
        LOGGER.info("Order status changed: {}", mapper.writeValueAsString(Collections.singletonMap("status", order.getStatus())));
        return order;
    }

    private RuntimeException paymentFailure(Order order, FeignException e) {
        boolean answered = e.status() > 0;
        boolean notSent = requestNotSent(e.getCause());
        if (!answered && !notSent) {
            LOGGER.error("Withdrawal outcome UNKNOWN for order {} (account {}, amount {}): order left in PROCESSING, "
                    + "check the account balance before changing it: {}", order.getId(), order.getAccountId(),
                    order.getPrice(), e.toString());
            return new ServiceUnavailableException("account-service did not answer; order " + order.getId()
                    + " is PROCESSING until the withdrawal is checked", e);
        }
        repository.changeStatus(order.getId(), OrderStatus.PROCESSING, OrderStatus.ACCEPTED);
        LOGGER.warn("Withdrawal failed for order {}, order back to ACCEPTED: {}", order.getId(), e.toString());
        return switch (e.status()) {
            case 409 -> new PaymentFailedException("Account " + order.getAccountId()
                    + " does not have enough funds to pay " + order.getPrice());
            case 404 -> new PaymentFailedException("Account " + order.getAccountId() + " no longer exists");
            default -> new ServiceUnavailableException("account-service could not withdraw the money (status "
                    + e.status() + ")", e);
        };
    }

    /**
     * True when the connection was never established, so account-service cannot have withdrawn:
     * refused, unknown host, no route, or a CONNECT timeout (the JDK client reports it as a
     * SocketTimeoutException "Connect timed out"; a read timeout is "Read timed out" and stays ambiguous).
     */
    static boolean requestNotSent(Throwable cause) {
        return RequestNotSent.isConnectionFailure(cause);
    }

    private Map<Long, Product> findProducts(List<Long> productIds) {
        List<Long> distinctIds = List.copyOf(new LinkedHashSet<>(productIds));
        List<Product> found;
        try {
            found = call("product-service", () -> productClient.findByIds(distinctIds));
        } catch (FeignException.NotFound e) {   // POST /ids never answers 404 when healthy
            throw new ServiceUnavailableException("product-service is unavailable (status 404)", e);
        }
        Map<Long, Product> byId = found.stream().collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        List<Long> missing = distinctIds.stream().filter(id -> !byId.containsKey(id)).toList();
        if (!missing.isEmpty())
            throw new InvalidOrderException("Unknown product ids: " + missing);
        LOGGER.info("Products found: {}", mapper.writeValueAsString(found));
        return byId;
    }

    private Customer findCustomer(Long customerId) {
        try {
            Customer customer = call("customer-service", () -> customerClient.findByIdWithAccounts(customerId));
            LOGGER.info("Customer found: {}", mapper.writeValueAsString(customer));
            return customer;
        } catch (FeignException.NotFound e) {
            throw new InvalidOrderException("Customer " + customerId + " not found");
        }
    }

    /**
     * Remote read, through the service's circuit breaker, retry and bulkhead: a 404 is left to the
     * caller, any other failure means the service is unavailable.
     */
    private <T> T call(String service, Supplier<T> call) {
        try {
            return resilientCalls.idempotent(service, call);
        } catch (FeignException.NotFound e) {
            throw e;
        } catch (FeignException e) {
            throw new ServiceUnavailableException(service + " is unavailable (status " + e.status() + ")", e);
        } catch (CallNotPermittedException | BulkheadFullException e) {
            throw unavailable(service, e);
        }
    }

    /** Fallback when Resilience4j refused the call: a 503 that says why, never invented data. */
    private ServiceUnavailableException unavailable(String service, RuntimeException e) {
        if (e instanceof CallNotPermittedException open) {
            var retryAfter = resilientCalls.openStateWait(open);
            return new ServiceUnavailableException(service + " is temporarily unavailable (circuit breaker open, recent calls failed); "
                    + "retry in " + Math.max(1, retryAfter.toSeconds()) + " s", e, retryAfter);
        }
        return new ServiceUnavailableException(service + " is overloaded (too many concurrent calls); retry later", e);
    }

}
