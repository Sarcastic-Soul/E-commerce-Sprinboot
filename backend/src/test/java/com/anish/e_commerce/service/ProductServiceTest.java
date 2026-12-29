package com.anish.e_commerce.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.anish.e_commerce.config.TransactionRetrier;
import com.anish.e_commerce.exception.BusinessException;
import com.anish.e_commerce.exception.ResourceNotFoundException;
import com.anish.e_commerce.model.Product;
import com.anish.e_commerce.repo.ProductRepo;
import java.math.BigDecimal;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.PlatformTransactionManager;

@ExtendWith(MockitoExtension.class)
public class ProductServiceTest {

    @Mock
    private ProductRepo productRepo; // We mock the database so tests run instantly

    @Mock
    private ImageHandleService imageHandleService;

    @Mock
    private NotificationService notificationService;

    @Spy
    private TransactionRetrier transactions = new TransactionRetrier(
        mock(PlatformTransactionManager.class)
    );

    @InjectMocks
    private ProductService productService; // Injects the mocked repo into the service

    private Product dummyProduct;

    @BeforeEach
    void setUp() {
        dummyProduct = new Product(
            1,
            "Test Duck",
            "A cool duck",
            "DuckCorp",
            new BigDecimal("19.99"),
            Product.ProductCategory.TOYS_GAMES,
            new Date(),
            true,
            10,
            "url"
        );
    }

    @Test
    void testGetAllProducts() {
        // Arrange: Create a fake Page of products
        Page<Product> dummyPage = new PageImpl<>(List.of(dummyProduct));

        // Tell the mock database to return the fake Page when asked for ANY Pageable
        when(productRepo.findByActiveTrue(any(PageRequest.class))).thenReturn(dummyPage);

        // Act: Call the actual service method with page 0, size 12
        Page<Product> productPage = productService.getAllProducts(0, 12, "newest");

        // Assert: Verify the results by extracting the content from the Page
        List<Product> products = productPage.getContent();
        assertEquals(1, products.size());
        assertEquals("Test Duck", products.get(0).getName());

        // Only active products are listed, newest first.
        org.mockito.ArgumentCaptor<PageRequest> captor =
            org.mockito.ArgumentCaptor.forClass(PageRequest.class);
        verify(productRepo, times(1)).findByActiveTrue(captor.capture());
        assertEquals(
            org.springframework.data.domain.Sort.Direction.DESC,
            captor.getValue().getSort().getOrderFor("createdAt").getDirection()
        );
    }

    @Test
    void testGetProductById_ThrowsExceptionWhenNotFound() {
        // Arrange: Tell the mock database to return empty for ID 99
        when(productRepo.findById(99)).thenReturn(Optional.empty());

        // Act & Assert: Verify that asking for ID 99 throws a RuntimeException
        RuntimeException exception = assertThrows(
            RuntimeException.class,
            () -> {
                productService.getProductById(99);
            }
        );

        assertEquals("Product not found with id: 99", exception.getMessage());
    }

    @Test
    void testUpdateProduct_WhenSetToUnavailable_QuantityIsZeroed() {
        // Arrange
        // 1. The existing product in the DB has quantity 10 and is available
        when(productRepo.findByIdForUpdate(1)).thenReturn(Optional.of(dummyProduct));

        // 2. The new incoming request sets available to FALSE
        Product updateRequest = new Product(
            1,
            "Test Duck",
            "A cool duck",
            "DuckCorp",
            new BigDecimal("19.99"),
            Product.ProductCategory.TOYS_GAMES,
            new Date(),
            false,
            50,
            "url" // User maliciously tries to set quantity to 50 while unavailable
        );

        // 3. Mock the save method to just return whatever is passed to it
        when(productRepo.save(any(Product.class))).thenAnswer(i ->
            i.getArguments()[0]
        );

        // Act
        Product result = productService.updateProduct(updateRequest, null);

        // Assert: The business logic should force the quantity to 0
        assertFalse(result.isAvailable());
        assertEquals(
            0,
            result.getQuantity(),
            "Quantity must be 0 if product is unavailable"
        );
        verify(productRepo, times(1)).save(any(Product.class));
    }

    @Test
    void testUpdateProduct_WhenImageUrlChanges_OldImageIsDeleted() {
        // Arrange
        String oldImageUrl = "http://old-image.com/duck.jpg";
        dummyProduct.setImageUrl(oldImageUrl);
        when(productRepo.findByIdForUpdate(1)).thenReturn(Optional.of(dummyProduct));

        // The update request comes in with a completely NEW image URL
        Product updateRequest = new Product(
            1,
            "Test Duck",
            "A cool duck",
            "DuckCorp",
            new BigDecimal("19.99"),
            Product.ProductCategory.TOYS_GAMES,
            new Date(),
            true,
            10,
            "http://new-image.com/duck.jpg"
        );

        when(productRepo.save(any(Product.class))).thenAnswer(i ->
            i.getArguments()[0]
        );

        // Act
        productService.updateProduct(updateRequest, null);

        // Assert: Verify the ImageHandleService was told to delete the OLD image
        verify(imageHandleService, times(1)).deleteImageByUrl(oldImageUrl);
        verify(productRepo, times(1)).save(any(Product.class));
    }

    @Test
    void testDeleteProduct_SoftDeletesAndKeepsImage() {
        String imageUrl = "http://image-to-keep.com/duck.jpg";
        dummyProduct.setImageUrl(imageUrl);
        when(productRepo.deactivate(1)).thenReturn(1);

        productService.deleteProduct(1);

        // Orders still show this product, so neither the row nor its image goes.
        // Saving the whole row would overwrite stock a checkout just took.
        verify(productRepo).deactivate(1);
        verify(productRepo, never()).save(any(Product.class));
        verify(productRepo, never()).deleteById(anyInt());
        verify(imageHandleService, never()).deleteImageByUrl(anyString());

        when(productRepo.deactivate(99)).thenReturn(0);
        assertThrows(ResourceNotFoundException.class, () -> productService.deleteProduct(99));
    }

    private Product edit(boolean available, int quantity) {
        return new Product(
            1, "Test Duck", "A cool duck", "DuckCorp", new BigDecimal("19.99"),
            Product.ProductCategory.TOYS_GAMES, new Date(), available, quantity, "url"
        );
    }

    @Test
    void testUpdateProduct_KeepsUnitsSoldWhileTheFormWasOpen() {
        dummyProduct.setQuantity(7); // the form was opened at 10; three were sold since
        when(productRepo.findByIdForUpdate(1)).thenReturn(Optional.of(dummyProduct));
        when(productRepo.save(any(Product.class))).thenAnswer(i -> i.getArguments()[0]);

        assertEquals(7, productService.updateProduct(edit(true, 10), 10).getQuantity());
        assertEquals(12, productService.updateProduct(edit(true, 15), 10).getQuantity());
        assertThrows(
            BusinessException.class,
            () -> productService.updateProduct(edit(true, 0), 20)
        );
        assertEquals(12, dummyProduct.getQuantity());
    }

    @Test
    void testUpdateProduct_TellsSoldOutFromSwitchedOff() {
        when(productRepo.findByIdForUpdate(1)).thenReturn(Optional.of(dummyProduct));
        when(productRepo.save(any(Product.class))).thenAnswer(i -> i.getArguments()[0]);

        // Sold out by buyers; the admin only edits the text.
        dummyProduct.setQuantity(0);
        dummyProduct.setAvailable(false);
        dummyProduct.setSoldOut(true);
        assertTrue(productService.updateProduct(edit(false, 0), 0).isSoldOut());

        // The form showed stock and the admin unticked it: a real "switch off".
        assertFalse(productService.updateProduct(edit(false, 5), 5).isSoldOut());
    }

    @Test
    void testUpdateProduct_KeepsTheImageWhenNoneIsSent() {
        when(productRepo.findByIdForUpdate(1)).thenReturn(Optional.of(dummyProduct));
        when(productRepo.save(any(Product.class))).thenAnswer(i -> i.getArguments()[0]);
        Product noImage = edit(true, 10);
        noImage.setImageUrl(null);

        assertEquals("url", productService.updateProduct(noImage, 10).getImageUrl());
        verifyNoInteractions(imageHandleService);
    }

    @Test
    void testCanonicalSort_MapsContractAndLegacyValues() {
        assertEquals("newest", ProductService.canonicalSort(null));
        assertEquals("newest", ProductService.canonicalSort("garbage"));
        assertEquals("price_asc", ProductService.canonicalSort("asc"));
        assertEquals("price_desc", ProductService.canonicalSort("DESC"));
        assertEquals("rating", ProductService.canonicalSort("rating"));
        assertEquals("name", ProductService.canonicalSort("name"));

        assertEquals(
            "averageRating",
            ProductService.toSort("rating").iterator().next().getProperty()
        );
        assertTrue(ProductService.toSort("price_desc").getOrderFor("price").isDescending());
    }

    @Test
    void testUpdateProduct_ReplacesGalleryOnlyWhenSent() {
        dummyProduct.getImages().add("http://a.jpg");
        when(productRepo.findByIdForUpdate(1)).thenReturn(Optional.of(dummyProduct));
        when(productRepo.save(any(Product.class))).thenAnswer(i -> i.getArguments()[0]);

        Product noGallery = new Product(
            1, "Test Duck", "A cool duck", "DuckCorp", new BigDecimal("19.99"),
            Product.ProductCategory.TOYS_GAMES, new Date(), true, 10, "url"
        );
        noGallery.setImages(null);
        assertEquals(List.of("http://a.jpg"), productService.updateProduct(noGallery, null).getImages());

        Product withGallery = new Product(
            1, "Test Duck", "A cool duck", "DuckCorp", new BigDecimal("19.99"),
            Product.ProductCategory.TOYS_GAMES, new Date(), true, 10, "url"
        );
        withGallery.setImages(List.of(" http://b.jpg ", "", "http://b.jpg", "http://c.jpg"));
        assertEquals(
            List.of("http://b.jpg", "http://c.jpg"),
            productService.updateProduct(withGallery, null).getImages()
        );
    }
}
