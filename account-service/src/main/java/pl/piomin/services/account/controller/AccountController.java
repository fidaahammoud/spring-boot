package pl.piomin.services.account.controller;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;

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

import pl.piomin.services.account.exception.AccountNotFoundException;
import pl.piomin.services.account.exception.BalanceNotEnoughException;
import pl.piomin.services.account.exception.DuplicateAccountNumberException;
import pl.piomin.services.account.model.Account;
import pl.piomin.services.account.repository.AccountRepository;
import tools.jackson.databind.ObjectMapper;

@RestController
public class AccountController {

    private static final Logger LOGGER = LoggerFactory.getLogger(AccountController.class);

    private final ObjectMapper mapper;
    private final AccountRepository repository;

    public AccountController(AccountRepository repository) {
        this.repository = repository;
        this.mapper = new ObjectMapper();
    }

    @PostMapping("/")
    @Transactional
    public Account add(@Valid @RequestBody Account account) {
        account.setId(null); // the database generates the id
        if (repository.existsByNumber(account.getNumber()))
            throw new DuplicateAccountNumberException(account.getNumber());
        return repository.save(account);
    }

    @PutMapping
    @Transactional
    public Account update(@Valid @RequestBody Account account) {
        if (account.getId() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "id is required to update an account");
        // Locks the row: an update cannot interleave with a withdrawal and silently undo it.
        repository.findByIdForUpdate(account.getId()).orElseThrow(() -> new AccountNotFoundException(account.getId()));
        if (repository.existsByNumberAndIdNot(account.getNumber(), account.getId()))
            throw new DuplicateAccountNumberException(account.getNumber());
        return repository.save(account);
    }

    @PutMapping("/withdraw/{id}/{amount}")
    @Transactional
    public Account withdraw(@PathVariable("id") Long id, @PathVariable("amount") @Positive int amount) {
        Account account = repository.findByIdForUpdate(id).orElseThrow(() -> new AccountNotFoundException(id));
        LOGGER.info("Account found: {}", mapper.writeValueAsString(account));
        if (amount > account.getBalance())
            throw new BalanceNotEnoughException("Not enough funds: id=" + id + ", amount=" + amount);
        account.setBalance(account.getBalance() - amount);
        LOGGER.info("Current balance: {}", mapper.writeValueAsString(Collections.singletonMap("balance", account.getBalance())));
        return repository.save(account);
    }

    /** Every account, oldest first (back-office listing; volumes are small in this application). */
    @GetMapping("/")
    public List<Account> findAll() {
        return repository.findAll(Sort.by("id"));
    }

    @GetMapping("/{id}")
    public Account findById(@PathVariable Long id) {
        return repository.findById(id).orElseThrow(() -> new AccountNotFoundException(id));
    }

    /** Accounts of a customer, oldest first (order-service picks the first one that can pay). */
    @GetMapping("/customer/{customerId}")
    public List<Account> findByCustomerId(@PathVariable Long customerId) {
        return repository.findByCustomerIdOrderById(customerId);
    }

    @PostMapping("/ids")
    public List<Account> find(@RequestBody List<Long> ids) {
        if (ids.stream().anyMatch(Objects::isNull))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ids must not contain null");
        return repository.findAllById(ids);
    }

    @DeleteMapping("/{id}")
    @Transactional
    public void delete(@PathVariable Long id) {
        if (!repository.existsById(id))
            throw new AccountNotFoundException(id);
        repository.deleteById(id);
    }

}
