package pl.piomin.services.order.service;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import feign.FeignException;
import feign.Request;
import feign.Response;
import feign.RetryableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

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
import pl.piomin.services.order.model.CustomerType;
import pl.piomin.services.order.model.Order;
import pl.piomin.services.order.model.OrderRequest;
import pl.piomin.services.order.model.OrderStatus;
import pl.piomin.services.order.model.Product;
import pl.piomin.services.order.repository.OrderRepository;
import pl.piomin.services.order.resilience.ResilientCalls;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Business rules of the order workflow, without Spring, database or other services. */
class OrderServiceTest {

    private final OrderRepository repository = mock(OrderRepository.class);
    private final AccountClient accountClient = mock(AccountClient.class);
    private final CustomerClient customerClient = mock(CustomerClient.class);
    private final ProductClient productClient = mock(ProductClient.class);
    private final OrderEventPublisher publisher = mock(OrderEventPublisher.class);
    private OrderService service;

    @BeforeEach
    void setUp() {
        service = new OrderService(repository, accountClient, customerClient, productClient, publisher, new DiscountPolicy(10),
                passThroughResilience());
        when(repository.save(any(Order.class))).thenAnswer(invocation -> {
            Order order = invocation.getArgument(0);
            order.setId(100L);
            return order;
        });
    }

    // ---------- helpers ----------

    /** Resilience4j that never interferes (no retry, circuit never opens): the rules alone are tested here. */
    static ResilientCalls passThroughResilience() {
        return new ResilientCalls(CircuitBreakerRegistry.ofDefaults(),
                RetryRegistry.of(RetryConfig.custom().maxAttempts(1).build()), BulkheadRegistry.ofDefaults());
    }

    private static Product product(long id, int price) {
        Product p = new Product();
        p.setId(id);
        p.setName("P" + id);
        p.setPrice(price);
        return p;
    }

    private static Customer customer(long id, CustomerType type, Account... accounts) {
        Customer c = new Customer();
        c.setId(id);
        c.setName("C" + id);
        c.setType(type);
        c.setAccounts(List.of(accounts));
        return c;
    }

    private static Order acceptedOrder(long id, long accountId, int price) {
        Order order = new Order();
        order.setId(id);
        order.setCustomerId(1L);
        order.setAccountId(accountId);
        order.setPrice(price);
        order.setStatus(OrderStatus.ACCEPTED);
        order.setProductIds(List.of(1L));
        return order;
    }

    private static Request request() {
        return Request.create(Request.HttpMethod.PUT, "http://account-service/withdraw/1/1", Map.of(), null,
                StandardCharsets.UTF_8, null);
    }

    private static FeignException httpError(int status) {
        Response response = Response.builder().status(status).reason("error").request(request())
                .headers(Map.of()).body("{}", StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("AccountClient#withdraw", response);
    }

    private static FeignException ioError(Throwable cause) {
        return new RetryableException(-1, cause.getMessage(), Request.HttpMethod.PUT, cause, (Long) null, request());
    }

    private static HttpStatus status(ErrorResponseException e) {
        return HttpStatus.valueOf(e.getStatusCode().value());
    }

    // ---------- create ----------

    @Test
    void duplicateProductIdsAreChargedForEachOccurrence() {
        when(productClient.findByIds(List.of(1L, 2L))).thenReturn(List.of(product(1, 1000), product(2, 500)));
        when(customerClient.findByIdWithAccounts(1L)).thenReturn(customer(1, CustomerType.NEW, new Account(5L, "n", 10_000)));

        Order order = service.create(new OrderRequest(1L, List.of(1L, 2L, 1L)));

        assertEquals(2500, order.getPrice());     // 1000 + 500 + 1000 (before: 1500)
        assertEquals(List.of(1L, 2L, 1L), order.getProductIds());
        assertEquals(OrderStatus.ACCEPTED, order.getStatus());
        verify(productClient).findByIds(List.of(1L, 2L));   // each product fetched once
        verify(publisher).publishOrderCreated(order);
    }

    @Test
    void discountCountsOnlyCompletedOrdersOfTheCustomer() {
        when(productClient.findByIds(List.of(1L))).thenReturn(List.of(product(1, 1000)));
        when(customerClient.findByIdWithAccounts(2L)).thenReturn(customer(2, CustomerType.REGULAR, new Account(4L, "n", 50_000)));
        when(repository.countByCustomerIdAndStatus(2L, OrderStatus.DONE)).thenReturn(1L);

        Order order = service.create(new OrderRequest(2L, List.of(1L)));

        assertEquals(940, order.getPrice());      // 5 % + 1 %, exact (double arithmetic gave 939)
        verify(repository).countByCustomerIdAndStatus(2L, OrderStatus.DONE);
    }

    @Test
    void firstAccountThatCanPayIsChosenAndExactBalanceIsEnough() {
        when(productClient.findByIds(List.of(1L))).thenReturn(List.of(product(1, 1000)));
        when(customerClient.findByIdWithAccounts(1L)).thenReturn(customer(1, CustomerType.NEW,
                new Account(7L, "a", 999), new Account(8L, "b", 1000), new Account(9L, "c", 5000)));

        Order order = service.create(new OrderRequest(1L, List.of(1L)));

        assertEquals(OrderStatus.ACCEPTED, order.getStatus());
        assertEquals(8L, order.getAccountId());   // balance == price (before: REJECTED-worthy, picked 9)
    }

    @Test
    void noAccountCanPayGivesARejectedOrderWithoutAccountNorPrice() {
        when(productClient.findByIds(List.of(1L))).thenReturn(List.of(product(1, 1000)));
        when(customerClient.findByIdWithAccounts(1L)).thenReturn(customer(1, CustomerType.NEW, new Account(7L, "a", 10)));

        Order order = service.create(new OrderRequest(1L, List.of(1L)));

        assertEquals(OrderStatus.REJECTED, order.getStatus());
        assertNull(order.getAccountId());
        assertEquals(0, order.getPrice());
        verify(repository).save(order);
        verify(publisher).publishOrderCreated(order);
    }

    @Test
    void customerWithoutAccountsGetsARejectedOrder() {
        when(productClient.findByIds(List.of(1L))).thenReturn(List.of(product(1, 1000)));
        Customer customer = customer(1, CustomerType.VIP);
        customer.setAccounts(null);
        when(customerClient.findByIdWithAccounts(1L)).thenReturn(customer);

        assertEquals(OrderStatus.REJECTED, service.create(new OrderRequest(1L, List.of(1L))).getStatus());
    }

    @Test
    void unknownProductIsRejectedWith422AndNothingIsSaved() {
        when(productClient.findByIds(List.of(1L, 99L))).thenReturn(List.of(product(1, 1000)));

        InvalidOrderException e = assertThrows(InvalidOrderException.class,
                () -> service.create(new OrderRequest(1L, List.of(1L, 99L))));

        assertEquals(HttpStatus.UNPROCESSABLE_CONTENT, status(e));
        assertTrue(e.getBody().getDetail().contains("99"));
        verify(repository, never()).save(any());
        verify(publisher, never()).publishOrderCreated(any());
    }

    @Test
    void unknownCustomerIsRejectedWith422() {
        when(productClient.findByIds(List.of(1L))).thenReturn(List.of(product(1, 1000)));
        when(customerClient.findByIdWithAccounts(42L)).thenThrow(httpError(404));

        InvalidOrderException e = assertThrows(InvalidOrderException.class,
                () -> service.create(new OrderRequest(42L, List.of(1L))));

        assertTrue(e.getBody().getDetail().contains("Customer 42"));
        verify(repository, never()).save(any());
    }

    @Test
    void unavailableDependencyGives503AndNothingIsSaved() {
        when(productClient.findByIds(List.of(1L))).thenThrow(httpError(503));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, status(assertThrows(ServiceUnavailableException.class,
                () -> service.create(new OrderRequest(1L, List.of(1L))))));

        doReturn(List.of(product(1, 1000))).when(productClient).findByIds(List.of(1L));
        when(customerClient.findByIdWithAccounts(1L)).thenThrow(ioError(new ConnectException("refused")));
        assertThrows(ServiceUnavailableException.class, () -> service.create(new OrderRequest(1L, List.of(1L))));

        verify(repository, never()).save(any());
    }

    @Test
    void totalLargerThanAnIntIsRejected() {
        when(productClient.findByIds(List.of(1L, 2L))).thenReturn(List.of(product(1, Integer.MAX_VALUE), product(2, 1)));
        when(customerClient.findByIdWithAccounts(1L)).thenReturn(customer(1, CustomerType.NEW));

        assertThrows(InvalidOrderException.class, () -> service.create(new OrderRequest(1L, List.of(1L, 2L))));
    }

    // ---------- accept ----------

    @Test
    void acceptWithdrawsThenMarksTheOrderDone() {
        when(repository.findById(5L)).thenReturn(Optional.of(acceptedOrder(5, 3, 2850)));
        when(repository.changeStatus(5L, OrderStatus.ACCEPTED, OrderStatus.PROCESSING)).thenReturn(1);

        Order order = service.accept(5L);

        assertEquals(OrderStatus.DONE, order.getStatus());
        verify(accountClient).withdraw(3L, 2850);
        verify(repository).changeStatus(5L, OrderStatus.PROCESSING, OrderStatus.DONE);
    }

    @Test
    void orderThatIsNotAcceptedCannotBeAcceptedAndNoMoneyMoves() {
        Order done = acceptedOrder(5, 3, 2850);
        done.setStatus(OrderStatus.DONE);
        when(repository.findById(5L)).thenReturn(Optional.of(done));
        when(repository.changeStatus(5L, OrderStatus.ACCEPTED, OrderStatus.PROCESSING)).thenReturn(0);

        OrderStateException e = assertThrows(OrderStateException.class, () -> service.accept(5L));

        assertEquals(HttpStatus.CONFLICT, status(e));
        assertTrue(e.getBody().getDetail().contains("DONE"));
        verify(accountClient, never()).withdraw(anyLong(), anyInt());
    }

    @Test
    void unknownOrderGives404() {
        when(repository.findById(5L)).thenReturn(Optional.empty());
        assertEquals(HttpStatus.NOT_FOUND, status(assertThrows(OrderNotFoundException.class, () -> service.accept(5L))));
    }

    @Test
    void notEnoughFundsPutsTheOrderBackToAcceptedWith409() {
        when(repository.findById(5L)).thenReturn(Optional.of(acceptedOrder(5, 3, 2850)));
        when(repository.changeStatus(5L, OrderStatus.ACCEPTED, OrderStatus.PROCESSING)).thenReturn(1);
        when(accountClient.withdraw(3L, 2850)).thenThrow(httpError(409));

        PaymentFailedException e = assertThrows(PaymentFailedException.class, () -> service.accept(5L));

        assertEquals(HttpStatus.CONFLICT, status(e));
        verify(repository).changeStatus(5L, OrderStatus.PROCESSING, OrderStatus.ACCEPTED);
        verify(repository, never()).changeStatus(5L, OrderStatus.PROCESSING, OrderStatus.DONE);
    }

    @Test
    void unreachableAccountServicePutsTheOrderBackToAcceptedWith503() {
        when(repository.findById(5L)).thenReturn(Optional.of(acceptedOrder(5, 3, 2850)));
        when(repository.changeStatus(5L, OrderStatus.ACCEPTED, OrderStatus.PROCESSING)).thenReturn(1);
        when(accountClient.withdraw(3L, 2850)).thenThrow(ioError(new ConnectException("Connection refused")));

        assertThrows(ServiceUnavailableException.class, () -> service.accept(5L));

        verify(repository).changeStatus(5L, OrderStatus.PROCESSING, OrderStatus.ACCEPTED);
    }

    @Test
    void timeoutLeavesTheOrderProcessingSoItCanNeverBePaidTwice() {
        when(repository.findById(5L)).thenReturn(Optional.of(acceptedOrder(5, 3, 2850)));
        when(repository.changeStatus(5L, OrderStatus.ACCEPTED, OrderStatus.PROCESSING)).thenReturn(1);
        when(accountClient.withdraw(3L, 2850)).thenThrow(ioError(new SocketTimeoutException("Read timed out")));

        assertThrows(ServiceUnavailableException.class, () -> service.accept(5L));

        verify(repository, never()).changeStatus(5L, OrderStatus.PROCESSING, OrderStatus.ACCEPTED);
        verify(repository, never()).changeStatus(5L, OrderStatus.PROCESSING, OrderStatus.DONE);
    }

    @Test
    void connectTimeoutPutsTheOrderBackToAcceptedBecauseNothingWasSent() {
        // Observed on the stack: a stopped container's cached address does not answer at all.
        when(repository.findById(5L)).thenReturn(Optional.of(acceptedOrder(5, 3, 2850)));
        when(repository.changeStatus(5L, OrderStatus.ACCEPTED, OrderStatus.PROCESSING)).thenReturn(1);
        when(accountClient.withdraw(3L, 2850)).thenThrow(ioError(new SocketTimeoutException("Connect timed out")));

        assertThrows(ServiceUnavailableException.class, () -> service.accept(5L));

        verify(repository).changeStatus(5L, OrderStatus.PROCESSING, OrderStatus.ACCEPTED);
    }

    @Test
    void requestNotSentClassification() {
        assertTrue(OrderService.requestNotSent(new ConnectException("Connection refused")));
        assertTrue(OrderService.requestNotSent(new java.net.UnknownHostException("account-service")));
        assertTrue(OrderService.requestNotSent(new java.net.NoRouteToHostException("No route to host")));
        assertTrue(OrderService.requestNotSent(new SocketTimeoutException("Connect timed out")));
        org.junit.jupiter.api.Assertions.assertFalse(OrderService.requestNotSent(new SocketTimeoutException("Read timed out")));
        org.junit.jupiter.api.Assertions.assertFalse(OrderService.requestNotSent(null));
    }

    @Test
    void freeOrderIsDoneWithoutWithdrawal() {
        when(repository.findById(5L)).thenReturn(Optional.of(acceptedOrder(5, 3, 0)));
        when(repository.changeStatus(5L, OrderStatus.ACCEPTED, OrderStatus.PROCESSING)).thenReturn(1);

        assertEquals(OrderStatus.DONE, service.accept(5L).getStatus());
        verify(accountClient, never()).withdraw(anyLong(), anyInt());
    }

    // ---------- Resilience4j fallbacks (docs/resilience.md) ----------

    /** An OrderService whose circuit breaker for the given dependency is open. */
    private OrderService withOpenCircuit(String dependency) {
        CircuitBreakerRegistry breakers = CircuitBreakerRegistry.ofDefaults();
        breakers.circuitBreaker(dependency).transitionToForcedOpenState();
        return new OrderService(repository, accountClient, customerClient, productClient, publisher, new DiscountPolicy(10),
                new ResilientCalls(breakers, RetryRegistry.of(RetryConfig.custom().maxAttempts(1).build()), BulkheadRegistry.ofDefaults()));
    }

    @Test
    void openAccountCircuitPutsTheOrderBackToAcceptedWith503AndRetryAfter() {
        OrderService open = withOpenCircuit("account-service");
        when(repository.findById(5L)).thenReturn(Optional.of(acceptedOrder(5, 3, 2850)));
        when(repository.changeStatus(5L, OrderStatus.ACCEPTED, OrderStatus.PROCESSING)).thenReturn(1);

        ServiceUnavailableException e = assertThrows(ServiceUnavailableException.class, () -> open.accept(5L));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, status(e));
        assertEquals("60", e.getHeaders().getFirst("Retry-After"));   // default wait of CircuitBreakerConfig
        assertTrue(e.getBody().getDetail().contains("circuit breaker open"), e.getBody().getDetail());
        verify(accountClient, never()).withdraw(anyLong(), anyInt());   // nothing sent: cannot have been paid
        verify(repository).changeStatus(5L, OrderStatus.PROCESSING, OrderStatus.ACCEPTED);
        verify(repository, never()).changeStatus(5L, OrderStatus.PROCESSING, OrderStatus.DONE);
    }

    @Test
    void fullAccountBulkheadPutsTheOrderBackToAcceptedWith503() {
        ResilientCalls full = mock(ResilientCalls.class);
        when(full.once(org.mockito.ArgumentMatchers.eq("account-service"), any())).thenThrow(
                io.github.resilience4j.bulkhead.BulkheadFullException.createBulkheadFullException(
                        io.github.resilience4j.bulkhead.Bulkhead.ofDefaults("account-service")));
        OrderService overloaded = new OrderService(repository, accountClient, customerClient, productClient, publisher,
                new DiscountPolicy(10), full);
        when(repository.findById(5L)).thenReturn(Optional.of(acceptedOrder(5, 3, 2850)));
        when(repository.changeStatus(5L, OrderStatus.ACCEPTED, OrderStatus.PROCESSING)).thenReturn(1);

        ServiceUnavailableException e = assertThrows(ServiceUnavailableException.class, () -> overloaded.accept(5L));

        assertTrue(e.getBody().getDetail().contains("overloaded"), e.getBody().getDetail());
        assertNull(e.getHeaders().getFirst("Retry-After"));
        verify(repository).changeStatus(5L, OrderStatus.PROCESSING, OrderStatus.ACCEPTED);
    }

    @Test
    void openProductOrCustomerCircuitGives503AndNothingIsSaved() {
        for (String dependency : List.of("product-service", "customer-service")) {
            OrderService open = withOpenCircuit(dependency);
            when(productClient.findByIds(List.of(1L))).thenReturn(List.of(product(1, 1000)));
            when(customerClient.findByIdWithAccounts(1L)).thenReturn(customer(1, CustomerType.NEW, new Account(5L, "n", 10_000)));

            ServiceUnavailableException e = assertThrows(ServiceUnavailableException.class,
                    () -> open.create(new OrderRequest(1L, List.of(1L))));

            assertTrue(e.getBody().getDetail().startsWith(dependency + " is temporarily unavailable"), e.getBody().getDetail());
            assertEquals("60", e.getHeaders().getFirst("Retry-After"));
        }
        verify(repository, never()).save(any(Order.class));   // no fallback order (no fake REJECTED order)
        verify(publisher, never()).publishOrderCreated(any(Order.class));
    }
}
