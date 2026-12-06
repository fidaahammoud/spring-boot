package pl.piomin.services.account.controller;

import java.util.Collections;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import pl.piomin.services.account.exception.BalanceNotEnoughException;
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
    public Account add(@RequestBody Account account) {
        account.setId(null); // the database generates the id
        return repository.save(account);
    }

    @PutMapping
    public Account update(@RequestBody Account account) {
        repository.findById(account.getId()).orElseThrow();
        return repository.save(account);
    }

    @PutMapping("/withdraw/{id}/{amount}")
    @Transactional
    public Account withdraw(@PathVariable("id") Long id, @PathVariable("amount") int amount) {
        Account account = repository.findByIdForUpdate(id).orElseThrow();
        if (amount > account.getBalance())
            throw new BalanceNotEnoughException("Not enough funds: id=" + id + ", amount=" + amount);
        LOGGER.info("Account found: {}", mapper.writeValueAsString(account));
        account.setBalance(account.getBalance() - amount);
        LOGGER.info("Current balance: {}", mapper.writeValueAsString(Collections.singletonMap("balance", account.getBalance())));
        return repository.save(account);
    }

    @GetMapping("/{id}")
    public Account findById(@PathVariable Long id) {
        return repository.findById(id).orElseThrow();
    }

    @GetMapping("/customer/{customerId}")
    public List<Account> findByCustomerId(@PathVariable Long customerId) {
        return repository.findByCustomerId(customerId);
    }

    @PostMapping("/ids")
    public List<Account> find(@RequestBody List<Long> ids) {
        return repository.findAllById(ids);
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable Long id) {
        repository.deleteById(id);
    }

}
