package pl.piomin.services.customer.controller;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import pl.piomin.services.customer.client.AccountClient;
import pl.piomin.services.customer.model.Account;
import pl.piomin.services.customer.model.Customer;
import pl.piomin.services.customer.repository.CustomerRepository;
import tools.jackson.databind.ObjectMapper;

@RestController
public class CustomerController {

    private static final Logger LOGGER = LoggerFactory.getLogger(CustomerController.class);

    private final ObjectMapper mapper;
    private final AccountClient accountClient;
    private final CustomerRepository repository;

    public CustomerController(AccountClient accountClient, CustomerRepository repository) {
        this.accountClient = accountClient;
        this.repository = repository;
        this.mapper = new ObjectMapper();
    }

    @PostMapping("/")
    public Customer add(@RequestBody Customer customer) {
        customer.setId(null); // the database generates the id
        return repository.save(customer);
    }

    @PutMapping
    public Customer update(@RequestBody Customer customer) {
        repository.findById(customer.getId()).orElseThrow();
        return repository.save(customer);
    }

    @GetMapping("/{id}")
    public Customer findById(@PathVariable Long id) {
        return repository.findById(id).orElseThrow();
    }

    @GetMapping("/withAccounts/{id}")
    public Customer findByIdWithAccounts(@PathVariable("id") Long id) {
        List<Account> accounts = accountClient.findByCustomer(id);
        LOGGER.info("Accounts found: {}", mapper.writeValueAsString(accounts));
        Customer c = repository.findById(id).orElseThrow();
        c.setAccounts(accounts);
        return c;
    }

    @PostMapping("/ids")
    public List<Customer> find(@RequestBody List<Long> ids) {
        return repository.findAllById(ids);
    }

    @DeleteMapping("/{id}")
    public void delete(@PathVariable Long id) {
        repository.deleteById(id);
    }

}
