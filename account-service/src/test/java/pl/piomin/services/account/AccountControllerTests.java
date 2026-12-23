package pl.piomin.services.account;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.consul.ConsulContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import pl.piomin.services.account.model.Account;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
@AutoConfigureRestTestClient
public class AccountControllerTests {

    @Autowired
    RestTestClient restClient;

    @Autowired
    JdbcTemplate jdbc;

    @Container
    static ConsulContainer consulContainer = new ConsulContainer("consul:1.15")
            .withConsulCommand("kv put config/account-service test=abc");

    // Throwaway PostgreSQL (same version as in docker-compose.yml); @ServiceConnection
    // points spring.datasource.* at it, and Flyway creates the schema and demo data.
    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:18.7-alpine");

    @BeforeAll
    static void init() {
        System.setProperty("spring.cloud.consul.port", consulContainer.getFirstMappedPort().toString());
        System.setProperty("spring.config.import", "optional:consul:localhost:" + consulContainer.getFirstMappedPort());
    }

    @Test
    void findAll() {
        List<Long> ids = List.of(1L, 2L, 3L);
        restClient.post().uri("/ids").body(ids)
                .exchange()
                .expectStatus().isOk()
                .expectBody(Account[].class)
                .value(accounts -> assertEquals(3, accounts.length));
    }

    @Test
    void findByCustomerId() {
        restClient.get().uri("/customer/{customerId}", 1L)
                .exchange()
                .expectBody(Account[].class)
                .value(accounts -> assertTrue(accounts.length > 0));
    }

    @Test
    void add() {
        Account a = new Account("2234567890", 50000, 10L);
        restClient.post().uri("/").body(a)
                .exchange()
                .expectStatus().isOk()
                .expectBody(Account.class)
                .value(Assertions::assertNotNull)
                .value(account -> assertNotNull(account.getId()));
    }

    @Test
    void withdrawOk() {
        restClient.put().uri("/withdraw/1/10000")
                .exchange()
                .expectBody(Account.class)
                .value(Assertions::assertNotNull)
                .value(account -> assertEquals(40000, account.getBalance()));
    }

    @Test
    void withdrawFailed() {
        // Not enough funds: 409 (was a generic 500), balance unchanged.
        restClient.put().uri("/withdraw/2/100000")
                .exchange()
                .expectStatus().isEqualTo(409)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail").isEqualTo("Not enough funds: id=2, amount=100000");
        assertEquals(50000, balance(2L));
    }

    private Account create(String number, int balance, long customerId) {
        return restClient.post().uri("/").body(new Account(number, balance, customerId))
                .exchange()
                .expectStatus().isOk()
                .returnResult(Account.class).getResponseBody();
    }

    private int balance(Long id) {
        return jdbc.queryForObject("SELECT balance FROM account WHERE id = ?", Integer.class, id);
    }

    @Test
    void withdrawRejectsZeroAndNegativeAmounts() {
        Account a = create("W-NEG-1", 1000, 50L);
        // A negative withdrawal used to ADD money to the account.
        restClient.put().uri("/withdraw/{id}/-500", a.getId()).exchange().expectStatus().isBadRequest();
        restClient.put().uri("/withdraw/{id}/0", a.getId()).exchange().expectStatus().isBadRequest();
        restClient.put().uri("/withdraw/{id}/abc", a.getId()).exchange().expectStatus().isBadRequest();
        assertEquals(1000, balance(a.getId()));
    }

    @Test
    void withdrawWholeBalanceIsAllowed() {
        Account a = create("W-ALL-1", 1000, 50L);
        restClient.put().uri("/withdraw/{id}/1000", a.getId()).exchange()
                .expectStatus().isOk()
                .expectBody(Account.class).value(acc -> assertEquals(0, acc.getBalance()));
        restClient.put().uri("/withdraw/{id}/1", a.getId()).exchange().expectStatus().isEqualTo(409);
    }

    @Test
    void unknownAccountGives404() {
        restClient.get().uri("/{id}", 999999).exchange()
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.detail").isEqualTo("Account 999999 not found");
        restClient.put().uri("/withdraw/999999/10").exchange().expectStatus().isNotFound();
        restClient.delete().uri("/{id}", 999999).exchange().expectStatus().isNotFound();
        Account ghost = new Account("GHOST", 10, 1L);
        ghost.setId(999999L);
        restClient.put().uri("/").body(ghost).exchange().expectStatus().isNotFound();
    }

    @Test
    void invalidAccountsAreRejectedWith400() {
        restClient.post().uri("/").contentType(MediaType.APPLICATION_JSON)
                .body("{\"number\":\" \",\"balance\":-1}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.errors.number").exists()
                .jsonPath("$.errors.balance").exists()
                .jsonPath("$.errors.customerId").exists();
        restClient.post().uri("/").contentType(MediaType.APPLICATION_JSON).body("{\"number\":\"X\",\"balance\":\"ten\",\"customerId\":1}")
                .exchange().expectStatus().isBadRequest();
        // update without id
        restClient.put().uri("/").body(new Account("NOID", 10, 1L)).exchange().expectStatus().isBadRequest();
        restClient.post().uri("/ids").contentType(MediaType.APPLICATION_JSON).body("[1,null]").exchange().expectStatus().isBadRequest();
    }

    @Test
    void accountNumbersAreUnique() {
        Account a = create("UNIQUE-1", 10, 60L);
        create("UNIQUE-2", 10, 60L);
        restClient.post().uri("/").body(new Account("UNIQUE-1", 99, 61L)).exchange().expectStatus().isEqualTo(409);
        // updating another account to an existing number is refused too...
        Account b = restClient.get().uri("/customer/60").exchange().returnResult(Account[].class).getResponseBody()[1];
        b.setNumber("UNIQUE-1");
        restClient.put().uri("/").body(b).exchange().expectStatus().isEqualTo(409);
        // ...but keeping its own number is fine
        a.setBalance(20);
        restClient.put().uri("/").body(a).exchange().expectStatus().isOk();
        assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM account WHERE number = 'UNIQUE-1'", Integer.class));
    }

    @Test
    void accountsOfACustomerAreSortedById() {
        Account first = create("SORT-1", 10, 70L);
        Account second = create("SORT-2", 10, 70L);
        restClient.get().uri("/customer/70").exchange()
                .expectBody(Account[].class)
                .value(accounts -> assertEquals(List.of(first.getId(), second.getId()),
                        java.util.Arrays.stream(accounts).map(Account::getId).toList()));
    }

    @Test
    void deleteRemovesTheAccount() {
        Account a = create("DEL-1", 10, 80L);
        restClient.delete().uri("/{id}", a.getId()).exchange().expectStatus().isOk();
        restClient.get().uri("/{id}", a.getId()).exchange().expectStatus().isNotFound();
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM account WHERE id = ?", Integer.class, a.getId()));
    }

    @Test
    void concurrentWithdrawalsNeverOverdraw() throws Exception {
        Account a = create("CONC-1", 5000, 90L);
        Callable<Integer> withdraw = () -> restClient.put().uri("/withdraw/{id}/1000", a.getId()).exchange()
                .returnResult(String.class).getStatus().value();
        ExecutorService pool = Executors.newFixedThreadPool(10);
        List<Future<Integer>> results = pool.invokeAll(Collections.nCopies(10, withdraw));
        pool.shutdown();
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> f : results) statuses.add(f.get());
        assertEquals(5, statuses.stream().filter(s -> s == 200).count(), statuses.toString());
        assertEquals(5, statuses.stream().filter(s -> s == 409).count(), statuses.toString());
        assertEquals(0, balance(a.getId()));
    }

    @Test
    void databaseRefusesInvalidRows() {
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO account (number, balance, customer_id) VALUES ('DB-1', -1, 1)"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO account (number, balance, customer_id) VALUES ('1234567890', 1, 1)"));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("INSERT INTO account (number, balance, customer_id) VALUES (NULL, 1, 1)"));
    }

    @Test
    void listsAllAccountsSortedById() {
        Account created = create("LIST-1", 10, 95L);
        restClient.get().uri("/").exchange()
                .expectStatus().isOk()
                .expectBody(Account[].class)
                .value(accounts -> {
                    List<Long> ids = java.util.Arrays.stream(accounts).map(Account::getId).toList();
                    assertTrue(ids.contains(created.getId()));
                    assertEquals(ids.stream().sorted().toList(), ids);
                    assertEquals(jdbc.queryForObject("SELECT count(*) FROM account", Integer.class), accounts.length);
                });
    }
}
