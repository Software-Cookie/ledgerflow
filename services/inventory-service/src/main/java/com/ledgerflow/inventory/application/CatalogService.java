package com.ledgerflow.inventory.application;

import com.ledgerflow.inventory.domain.Product;
import com.ledgerflow.inventory.domain.ProductRepository;
import com.ledgerflow.inventory.domain.Reservation;
import com.ledgerflow.inventory.domain.ReservationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class CatalogService {

    private final ProductRepository products;
    private final ReservationRepository reservations;

    public CatalogService(ProductRepository products, ReservationRepository reservations) {
        this.products = products;
        this.reservations = reservations;
    }

    @Transactional(readOnly = true)
    public List<Product> products() {
        return products.findAllByOrderByMerchantIdAscSkuAsc();
    }

    @Transactional(readOnly = true)
    public Optional<Product> product(String sku) {
        return products.findById(sku);
    }

    @Transactional
    public Optional<Product> restock(String sku, int quantity) {
        return products.findById(sku).map(p -> {
            p.restock(quantity);
            return products.saveAndFlush(p);
        });
    }

    @Transactional(readOnly = true)
    public Optional<Reservation> reservation(UUID orderId) {
        return reservations.findById(orderId);
    }
}
