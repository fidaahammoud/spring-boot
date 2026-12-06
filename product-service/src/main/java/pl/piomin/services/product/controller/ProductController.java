package pl.piomin.services.product.controller;

import java.util.Collections;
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

import pl.piomin.services.product.model.Product;
import pl.piomin.services.product.repository.ProductRepository;
import tools.jackson.databind.ObjectMapper;

@RestController
public class ProductController {

	private static final Logger LOGGER = LoggerFactory.getLogger(ProductController.class);
	
	private final ObjectMapper mapper;
	private final ProductRepository repository;

	public ProductController(ProductRepository repository) {
		this.repository = repository;
		this.mapper = new ObjectMapper();
	}
	
	@PostMapping
	public Product add(@RequestBody Product product) {
		product.setId(null); // the database generates the id
		return repository.save(product);
	}
	
	@PutMapping
	public Product update(@RequestBody Product product) {
		repository.findById(product.getId()).orElseThrow();
		return repository.save(product);
	}
	
	@GetMapping("/{id}")
	public Product findById(@PathVariable Long id) {
		return repository.findById(id).orElse(null);
	}
	
	@PostMapping("/ids")
	public List<Product> find(@RequestBody List<Long> ids) {
		List<Product> products = repository.findAllById(ids);
		LOGGER.info("Products found: {}", mapper.writeValueAsString(Collections.singletonMap("count", products.size())));
		return products;
	}
	
	@DeleteMapping("/{id}")
	public void delete(@PathVariable Long id) {
		repository.deleteById(id);
	}
	
}
