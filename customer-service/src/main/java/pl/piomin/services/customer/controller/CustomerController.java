package pl.piomin.services.customer.controller;

import java.util.List;
import java.util.Objects;

import feign.FeignException;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import jakarta.validation.Valid;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.data.domain.Sort;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import pl.piomin.services.customer.client.AccountClient;
import pl.piomin.services.customer.exception.AccountServiceUnavailableException;
import pl.piomin.services.customer.exception.CustomerHasAccountsException;
import pl.piomin.services.customer.exception.CustomerNotFoundException;
import pl.piomin.services.customer.model.Account;
import pl.piomin.services.customer.model.Customer;
import pl.piomin.services.customer.repository.CustomerRepository;
import pl.piomin.services.customer.resilience.ResilientCalls;
import tools.jackson.databind.ObjectMapper;

@RestController
public class CustomerController {

    private static final Logger LOGGER = LoggerFactory.getLogger(CustomerController.class);

    private final ObjectMapper mapper;
    private final AccountClient accountClient;
    private final CustomerRepository repository;
    private final ResilientCalls resilientCalls;

    public CustomerController(AccountClient accountClient, CustomerRepository repository, ResilientCalls resilientCalls) {
        this.accountClient = accountClient;
        this.repository = repository;
        this.resilientCalls = resilientCalls;
        this.mapper = new ObjectMapper();
    }

    @PostMapping("/")
    public Customer add(@Valid @RequestBody Customer customer) {
        customer.setId(null); // the database generates the id
        return repository.save(customer);
    }

    @PutMapping
    @Transactional
    public Customer update(@Valid @RequestBody Customer customer) {
        if (customer.getId() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "id is required to update a customer");
        repository.findById(customer.getId()).orElseThrow(() -> new CustomerNotFoundException(customer.getId()));
        return repository.save(customer);
    }

    /** Every customer, oldest first (without accounts: see /withAccounts/{id}). */
    @GetMapping("/")
    public List<Customer> findAll() {
        return repository.findAll(Sort.by("id"));
    }

    @GetMapping("/{id}")
    public Customer findById(@PathVariable Long id) {
        return repository.findById(id).orElseThrow(() -> new CustomerNotFoundException(id));
    }

    @GetMapping("/withAccounts/{id}")
    public Customer findByIdWithAccounts(@PathVariable("id") Long id) {
        // Unknown customer: 404 without calling account-service.
        Customer c = repository.findById(id).orElseThrow(() -> new CustomerNotFoundException(id));
        List<Account> accounts = accountsOf(id);
        LOGGER.info("Accounts found: {}", mapper.writeValueAsString(accounts));
        c.setAccounts(accounts);
        return c;
    }

    @PostMapping("/ids")
    public List<Customer> find(@RequestBody List<Long> ids) {
        if (ids.stream().anyMatch(Objects::isNull))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ids must not contain null");
        return repository.findAllById(ids);
    }

    /** Refused (409) while the customer still owns accounts in account-service. */
    @DeleteMapping("/{id}")
    public void delete(@PathVariable Long id) {
        if (!repository.existsById(id))
            throw new CustomerNotFoundException(id);
        List<Account> accounts = accountsOf(id);
        if (!accounts.isEmpty())
            throw new CustomerHasAccountsException(id, accounts.size());
        repository.deleteById(id);
    }

    /**
     * Accounts of the customer, through the account-service circuit breaker, retry and bulkhead
     * (docs/resilience.md). Never answers with an empty account list when account-service fails:
     * order-service would then reject the order as if the customer had no money.
     */
    private List<Account> accountsOf(Long customerId) {
        try {
            return resilientCalls.idempotent("account-service", () -> accountClient.findByCustomer(customerId));
        } catch (FeignException e) {
            throw new AccountServiceUnavailableException(e);
        } catch (CallNotPermittedException e) {
            var retryAfter = resilientCalls.openStateWait(e);
            throw new AccountServiceUnavailableException("account-service is temporarily unavailable (circuit breaker open, "
                    + "recent calls failed); retry in " + Math.max(1, retryAfter.toSeconds()) + " s", e, retryAfter);
        } catch (BulkheadFullException e) {
            throw new AccountServiceUnavailableException("account-service is overloaded (too many concurrent calls); retry later", e);
        }
    }

}
