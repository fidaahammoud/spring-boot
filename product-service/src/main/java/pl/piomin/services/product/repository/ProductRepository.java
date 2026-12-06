package pl.piomin.services.product.repository;

import org.springframework.data.jpa.repository.JpaRepository;

import pl.piomin.services.product.model.Product;

public interface ProductRepository extends JpaRepository<Product, Long> {

}
