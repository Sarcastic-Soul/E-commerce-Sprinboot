package com.anish.e_commerce.model;

import jakarta.persistence.*;
import com.fasterxml.jackson.annotation.JsonIgnore;
import java.io.Serializable;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.BatchSize;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Data
@NoArgsConstructor
public class Product implements Serializable {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    // bigint in the database: Aurora DSQL only has bigint identity columns.
    @JdbcTypeCode(SqlTypes.BIGINT)
    private int id;

    private String name;
    private String description;
    private String brand;
    private BigDecimal price;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ProductCategory category;

    @Column(name = "created_at")
    private Date createdAt;

    private boolean available;
    private int quantity;

    // True when the last sale switched `available` off, false when an admin did.
    // Returned stock puts a sold-out product back on sale, never a disabled one.
    @JsonIgnore
    @Column(nullable = false)
    private boolean soldOut;

    // True for the Rush demo's own product, which the shop hides; otherwise null.
    @JsonIgnore
    private Boolean demo;

    private String imageUrl;

    // Soft delete: order history still points at the row, so it is hidden, not removed.
    @Column(nullable = false)
    private boolean active = true;

    // Denormalised from reviews so listing/sorting by rating needs no join.
    @Column(nullable = false)
    private double averageRating;

    @Column(nullable = false)
    private int reviewCount;

    // Extra gallery images; the main one stays in imageUrl. EAGER because the
    // entity is cached and serialized outside any session.
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(
        name = "product_images",
        joinColumns = @JoinColumn(name = "product_id")
    )
    @OrderColumn(name = "image_order")
    @Column(name = "url", length = 1000)
    @BatchSize(size = 50)
    private List<String> images = new ArrayList<>();

    /** False for deleted products and the Rush demo's. */
    @JsonIgnore
    public boolean isInShop() {
        return active && demo == null;
    }

    /** The original all-args shape, kept for the seeder and tests. */
    public Product(
        int id,
        String name,
        String description,
        String brand,
        BigDecimal price,
        ProductCategory category,
        Date createdAt,
        boolean available,
        int quantity,
        String imageUrl
    ) {
        this.id = id;
        this.name = name;
        this.description = description;
        this.brand = brand;
        this.price = price;
        this.category = category;
        this.createdAt = createdAt;
        this.available = available;
        this.quantity = quantity;
        this.imageUrl = imageUrl;
    }

    public enum ProductCategory {
        ELECTRONICS,
        FASHION,
        HOME_KITCHEN,
        BEAUTY_PERSONAL_CARE,
        BOOKS_STATIONERY,
        HEALTH_WELLNESS,
        TOYS_GAMES,
        SPORTS_OUTDOORS,
        AUTOMOTIVE,
        GROCERIES_GOURMET_FOOD,
    }
}
