package com.ledgerflow.inventory.web;

import com.ledgerflow.inventory.application.CatalogService;
import com.ledgerflow.inventory.domain.Product;
import com.ledgerflow.inventory.domain.Reservation;
import com.ledgerflow.money.Money;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/inventory")
public class InventoryController {

    public record ProductView(String sku, String name, String description, String merchantId, long priceMinor,
                              String currency, String price, int available, int allocated, long version,
                              Instant updatedAt) {
        static ProductView of(Product p) {
            return new ProductView(p.getSku(), p.getName(), p.getDescription(), p.getMerchantId(), p.getPriceMinor(),
                    p.getCurrency(), Money.of(p.getPriceMinor(), p.getCurrency()).format(), p.getAvailable(),
                    p.getAllocated(), p.getVersion(), p.getUpdatedAt());
        }
    }

    public record ReservationView(UUID orderId, UUID sagaId, String status, String reason, List<Reservation.Line> lines,
                                  Instant createdAt, Instant updatedAt) {
        static ReservationView of(Reservation r) {
            return new ReservationView(r.getOrderId(), r.getSagaId(), r.getStatus().name(), r.getReason(), r.getLines(),
                    r.getCreatedAt(), r.getUpdatedAt());
        }
    }

    public record RestockRequest(@Min(1) @Max(100_000) int quantity) {
    }

    private final CatalogService catalog;

    public InventoryController(CatalogService catalog) {
        this.catalog = catalog;
    }

    @GetMapping("/products")
    public List<ProductView> products() {
        return catalog.products().stream().map(ProductView::of).toList();
    }

    @GetMapping("/products/{sku}")
    public ResponseEntity<ProductView> product(@PathVariable String sku) {
        return ResponseEntity.of(catalog.product(sku).map(ProductView::of));
    }

    @PostMapping("/products/{sku}/restock")
    public ResponseEntity<ProductView> restock(@PathVariable String sku, @Valid @RequestBody RestockRequest request) {
        return ResponseEntity.of(catalog.restock(sku, request.quantity()).map(ProductView::of));
    }

    @GetMapping("/reservations/{orderId}")
    public ResponseEntity<ReservationView> reservation(@PathVariable UUID orderId) {
        return ResponseEntity.of(catalog.reservation(orderId).map(ReservationView::of));
    }
}
