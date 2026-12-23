package pl.piomin.services.product.controller;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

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

import pl.piomin.services.product.exception.ProductNotFoundException;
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
	public Product add(@Valid @RequestBody Product product) {
		product.setId(null); // the database generates the id
		return repository.save(product);
	}

	@PutMapping
	@Transactional
	public Product update(@Valid @RequestBody Product product) {
		if (product.getId() == null)
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "id is required to update a product");
		repository.findById(product.getId()).orElseThrow(() -> new ProductNotFoundException(product.getId()));
		return repository.save(product);
	}

	/** Every product, oldest first. */
	@GetMapping("/")
	public List<Product> findAll() {
		return repository.findAll(Sort.by("id"));
	}

	@GetMapping("/{id}")
	public Product findById(@PathVariable Long id) {
		return repository.findById(id).orElseThrow(() -> new ProductNotFoundException(id));
	}

	/** Products with the given ids; unknown ids are simply absent from the result. */
	@PostMapping("/ids")
	public List<Product> find(@RequestBody List<Long> ids) {
		if (ids.stream().anyMatch(Objects::isNull))
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "ids must not contain null");
		List<Product> products = repository.findAllById(ids);
		LOGGER.info("Products found: {}", mapper.writeValueAsString(Collections.singletonMap("count", products.size())));
		return products;
	}

	@DeleteMapping("/{id}")
	@Transactional
	public void delete(@PathVariable Long id) {
		if (!repository.existsById(id))
			throw new ProductNotFoundException(id);
		repository.deleteById(id);
	}

}
