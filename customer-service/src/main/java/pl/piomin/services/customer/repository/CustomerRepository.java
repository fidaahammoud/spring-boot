package pl.piomin.services.customer.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import pl.piomin.services.customer.model.Customer;

public interface CustomerRepository extends JpaRepository<Customer, Long> {

}
