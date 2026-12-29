package com.anish.e_commerce.repo;

import com.anish.e_commerce.model.Product;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

@Repository
public interface ProductRepo extends JpaRepository<Product, Integer> {
    // "demo IS NULL" keeps the Rush demo's product out of the shop and its numbers.
    @Query("SELECT p FROM Product p WHERE p.active = true AND p.demo IS NULL")
    Page<Product> findByActiveTrue(Pageable pageable);

    Optional<Product> findFirstByName(String name);

    @Query(
        "SELECT p FROM Product p WHERE p.active = true AND p.demo IS NULL " +
            "AND (:keyword IS NULL OR :keyword = '' OR LOWER(p.name) LIKE LOWER(CONCAT('%', :keyword, '%')) OR LOWER(p.brand) LIKE LOWER(CONCAT('%', :keyword, '%'))) " +
            "AND (:category IS NULL OR p.category = :category) " +
            "AND (:minPrice IS NULL OR p.price >= :minPrice) " +
            "AND (:maxPrice IS NULL OR p.price <= :maxPrice)" +
            "AND (:available IS NULL OR p.available = :available) "
    )
    List<Product> filterProducts(
        @Param("keyword") String keyword,
        @Param("category") Product.ProductCategory category,
        @Param("minPrice") java.math.BigDecimal minPrice,
        @Param("maxPrice") java.math.BigDecimal maxPrice,
        @Param("available") Boolean available,
        Pageable pageable
    );

    @Query(
        "SELECT p FROM Product p WHERE p.active = true AND p.demo IS NULL AND (" +
            "LOWER(p.name) LIKE LOWER(CONCAT('%', :keyword, '%')) OR " +
            "LOWER(p.description) LIKE LOWER(CONCAT('%', :keyword, '%')) OR " +
            "LOWER(p.brand) LIKE LOWER(CONCAT('%', :keyword, '%')) OR " +
            "LOWER(p.category) LIKE LOWER(CONCAT('%', :keyword, '%')))"
    )
    List<Product> searchProducts(
        @Param("keyword") String keyword,
        Pageable pageable
    );

    @Query("SELECT COUNT(p) FROM Product p WHERE p.active = true AND p.demo IS NULL")
    long countByActiveTrue();

    @Query(
        "SELECT COUNT(p) FROM Product p WHERE p.active = true AND p.demo IS NULL AND (p.available = false OR p.quantity = 0)"
    )
    long countOutOfStock();

    @Query(
        "SELECT p FROM Product p WHERE p.active = true AND p.demo IS NULL AND p.quantity <= :threshold " +
            "ORDER BY p.quantity ASC, p.name ASC"
    )
    List<Product> findLowStock(@Param("threshold") int threshold);

    @Query("SELECT p FROM Product p WHERE p.demo IS NULL ORDER BY p.id")
    List<Product> findAllByOrderByIdAsc();

    Optional<Product> findFirstByDemoTrue();

    /**
     * For admin edits: holds the row until commit, so a checkout cannot take stock
     * between reading the quantity and writing it back. Written out because the lock
     * Hibernate picks for PostgreSQL (FOR NO KEY UPDATE) does not exist on Aurora DSQL.
     */
    @Query(value = "SELECT * FROM product WHERE id = :id FOR UPDATE", nativeQuery = true)
    Optional<Product> findByIdForUpdate(@Param("id") int id);

    /**
     * Atomic reserve: the WHERE re-checks stock in the same statement that takes it,
     * so two checkouts racing for the last unit cannot both succeed (a read-then-write
     * in Java could). Returns 0 when the stock is not there.
     */
    @Modifying
    @Query(
        "UPDATE Product p SET p.quantity = p.quantity - :qty " +
            "WHERE p.id = :id AND p.quantity >= :qty AND p.active = true AND p.available = true"
    )
    int reserveStock(@Param("id") int id, @Param("qty") int qty);

    @Modifying
    @Query(
        "UPDATE Product p SET p.available = false, p.soldOut = true " +
            "WHERE p.id = :id AND p.quantity <= 0 AND p.available = true"
    )
    int markSoldOutIfEmpty(@Param("id") int id);

    @Modifying
    @Query("UPDATE Product p SET p.active = false WHERE p.id = :id")
    int deactivate(@Param("id") int id);

    /** Puts a sold-out product back on sale; one an admin switched off stays off. */
    @Modifying
    @Query(
        "UPDATE Product p SET p.quantity = p.quantity + :qty, " +
            "p.available = CASE WHEN p.soldOut = true THEN true ELSE p.available END, " +
            "p.soldOut = false WHERE p.id = :id"
    )
    int restoreStock(@Param("id") int id, @Param("qty") int qty);

    @Modifying
    @Query(
        "UPDATE Product p SET p.averageRating = :avg, p.reviewCount = :count WHERE p.id = :id"
    )
    int updateRating(
        @Param("id") int id,
        @Param("avg") double avg,
        @Param("count") int count
    );
}
