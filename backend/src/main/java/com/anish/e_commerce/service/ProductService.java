package com.anish.e_commerce.service;

import com.anish.e_commerce.config.TransactionRetrier;
import com.anish.e_commerce.exception.BusinessException;
import com.anish.e_commerce.exception.ResourceNotFoundException;
import com.anish.e_commerce.model.Product;
import com.anish.e_commerce.repo.ProductRepo;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ProductService {

    // Neither /products/filter nor /products/search paginates on the frontend (a
    // real pagination UI for the filtered view is a separate, deliberately deferred
    // change) — this cap just stops either from becoming an unbounded full-table
    // scan as the catalog grows, without changing the response shape.
    private static final int MAX_UNPAGINATED_RESULTS = 200;

    private final ProductRepo productRepo;
    private final ImageHandleService imageHandleService;
    private final NotificationService notificationService;
    private final TransactionRetrier transactions;

    /**
     * Collapses any client value to one of the known sort keys before it reaches a
     * cache key, so junk values cannot mint unlimited cache entries.
     */
    public static String canonicalSort(String sort) {
        String key = sort == null ? "" : sort.trim().toLowerCase();
        return switch (key) {
            case "price_asc", "asc" -> "price_asc";
            case "price_desc", "desc" -> "price_desc";
            case "rating", "name" -> key;
            default -> "newest";
        };
    }

    /**
     * Maps the contract's sort values to a Sort. Unknown values fall back to newest;
     * the legacy "asc"/"desc" from the filter endpoint still mean price.
     */
    static Sort toSort(String sort) {
        return switch (canonicalSort(sort)) {
            case "price_asc" -> Sort.by(Sort.Order.asc("price"), Sort.Order.asc("id"));
            case "price_desc" -> Sort.by(Sort.Order.desc("price"), Sort.Order.asc("id"));
            case "rating" -> Sort.by(
                Sort.Order.desc("averageRating"),
                Sort.Order.desc("reviewCount"),
                Sort.Order.asc("id")
            );
            case "name" -> Sort.by(Sort.Order.asc("name"), Sort.Order.asc("id"));
            default -> Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
        };
    }

    // Sort is part of the key, otherwise one ordering would be served for all.
    @Cacheable(
        value = "products",
        key = "'page-' + #page + '-size-' + #size + '-sort-' + #sort"
    )
    public Page<Product> getAllProducts(int page, int size, String sort) {
        Pageable pageable = PageRequest.of(page, size, toSort(sort));
        return productRepo.findByActiveTrue(pageable);
    }

    /**
     * Returns inactive (soft-deleted) products too; the controller hides those from
     * everyone but admins. Cached as-is so both audiences share one entry.
     */
    @Cacheable(value = "product", key = "#id")
    public Product getProductById(int id) {
        return productRepo
            .findById(id)
            .orElseThrow(() ->
                new ResourceNotFoundException("Product not found with id: " + id)
            );
    }

    @Cacheable(
        value = "products",
        key = "{#keyword, #category, #minPrice, #maxPrice, #available, #sortDir}"
    )
    public List<Product> getFilteredProducts(
        String keyword,
        Product.ProductCategory category,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        Boolean available,
        String sortDir
    ) {
        Pageable pageable = PageRequest.of(
            0,
            MAX_UNPAGINATED_RESULTS,
            toSort(sortDir)
        );

        return productRepo.filterProducts(
            keyword,
            category,
            minPrice,
            maxPrice,
            available,
            pageable
        );
    }

    private void enforceStockRules(Product product) {
        // Rule 1: No negative inventory
        if (product.getQuantity() < 0) {
            throw new IllegalArgumentException(
                "Product quantity cannot be negative."
            );
        }

        // Rule 2: If manually marked unavailable, wipe the stock
        if (!product.isAvailable()) {
            product.setQuantity(0);
        }

        // Rule 3: If stock is 0, it CANNOT be available. Remember that it is only
        // sold out, so returned stock can put it back on sale.
        product.setSoldOut(product.isAvailable() && product.getQuantity() == 0);
        if (product.getQuantity() == 0) {
            product.setAvailable(false);
        }
    }

    @Caching(
        evict = {
            @CacheEvict(value = "products", allEntries = true),
            @CacheEvict(value = "product", key = "#result.id"),
        }
    )
    public Product addProduct(Product product) throws IOException {
        enforceStockRules(product);
        return productRepo.save(product);
    }

    private record Updated(Product product, String replacedImage) {}

    /**
     * @param originalQuantity the stock the admin saw when the form was opened. Units
     *     may have been sold since, so only the difference is applied: writing the
     *     typed number back would bring sold units to life again. Null sets the
     *     typed quantity as is.
     */
    @Caching(
        evict = {
            @CacheEvict(value = "products", allEntries = true),
            @CacheEvict(value = "product", key = "#changes.id"),
        }
    )
    public Product updateProduct(Product changes, Integer originalQuantity) {
        Updated updated = transactions.call(() -> applyUpdate(changes, originalQuantity));
        // Only once the change is saved: a rollback must not leave a missing image.
        if (updated.replacedImage() != null) {
            imageHandleService.deleteImageByUrl(updated.replacedImage());
        }
        return updated.product();
    }

    private Updated applyUpdate(Product changes, Integer originalQuantity) {
        Product existing = productRepo
            .findByIdForUpdate(changes.getId())
            .orElseThrow(() -> notFound(changes.getId()));

        int stockBefore = existing.getQuantity();
        int stockAfter = changes.getQuantity();
        if (originalQuantity != null && changes.isAvailable()) {
            stockAfter = stockBefore + changes.getQuantity() - originalQuantity;
            if (stockAfter < 0) {
                throw new BusinessException(
                    "Only " + stockBefore + " left: some were sold while you were editing"
                );
            }
        }
        // Saving a sold-out product with "available" still off is not a decision to
        // take it off sale, unless the form showed stock and the admin unticked it.
        boolean staysSoldOut =
            existing.isSoldOut() &&
            !changes.isAvailable() &&
            (originalQuantity == null || originalQuantity == 0);

        existing.setName(changes.getName());
        existing.setDescription(changes.getDescription());
        existing.setBrand(changes.getBrand());
        existing.setPrice(changes.getPrice());
        existing.setCategory(changes.getCategory());
        existing.setAvailable(changes.isAvailable());
        existing.setQuantity(stockAfter);
        enforceStockRules(existing);
        if (staysSoldOut) existing.setSoldOut(true);

        if (stockBefore == 0 && existing.isAvailable()) {
            notificationService.notifyUsersOnRestock(existing);
        }

        String replacedImage = null;
        if (changes.getImageUrl() != null) {
            if (!Objects.equals(existing.getImageUrl(), changes.getImageUrl())) {
                replacedImage = existing.getImageUrl();
            }
            existing.setImageUrl(changes.getImageUrl());
        }
        // null = the client did not send a gallery; leave it alone. Mutated in place
        // so Hibernate keeps tracking the same collection instance.
        if (changes.getImages() != null) {
            List<String> images = cleanImages(changes.getImages());
            existing.getImages().clear();
            existing.getImages().addAll(images);
        }
        return new Updated(productRepo.save(existing), replacedImage);
    }

    /**
     * Soft delete. Order history still references the row (and shows its image), so
     * the product is only hidden from the catalog, never removed. Touches that one
     * column, so a checkout happening at the same time keeps its stock change.
     */
    @Caching(
        evict = {
            @CacheEvict(value = "products", allEntries = true),
            @CacheEvict(value = "product", key = "#id"),
        }
    )
    public void deleteProduct(int id) {
        if (transactions.call(() -> productRepo.deactivate(id)) == 0) {
            throw notFound(id);
        }
    }

    private static ResourceNotFoundException notFound(int id) {
        return new ResourceNotFoundException("Product not found with id: " + id);
    }

    /** Drops blanks and duplicates, keeps order. */
    public static List<String> cleanImages(List<String> images) {
        if (images == null) return new java.util.ArrayList<>();
        return images
            .stream()
            .filter(Objects::nonNull)
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .distinct()
            .collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new));
    }

    public List<Product> searchProducts(String keyword) {
        return productRepo.searchProducts(
            keyword,
            PageRequest.of(0, MAX_UNPAGINATED_RESULTS)
        );
    }
}
