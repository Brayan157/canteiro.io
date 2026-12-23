package com.renovar.canteiro.io.ppe.domain;

import org.springframework.data.domain.Page;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PpeCatalogRepository {
    List<Warehouse> warehouses(PpeScope scope);
    Optional<Warehouse> warehouse(PpeScope scope, UUID id);
    boolean warehouseNameTaken(UUID company, String name, UUID except);
    void insertWarehouse(UUID company, Warehouse warehouse, Instant at);
    boolean updateWarehouse(UUID company, Warehouse warehouse);
    /** Trava o almoxarifado contra entradas simultâneas até o fim da transação. */
    void lockWarehouse(UUID company, UUID id, boolean forChange);
    boolean warehouseHasMovements(UUID company, UUID id);
    boolean warehouseHasBalance(UUID company, UUID id);

    Page<PpeItem> items(UUID company, String search, Boolean active, int page, int size);
    Optional<PpeItem> item(UUID company, UUID id);
    Optional<PpeItem> itemBySize(UUID company, UUID sizeId);
    boolean itemNameTaken(UUID company, String name, UUID except);
    void insertItem(UUID company, PpeItem item, Instant at);
    boolean updateItem(UUID company, PpeItem item);
    void saveSize(UUID company, UUID itemId, PpeItem.Size size, int position);
    void lockItem(UUID company, UUID id, boolean forChange);
    boolean itemHasLots(UUID company, UUID itemId);
    boolean sizeHasBalance(UUID company, UUID sizeId);
    void setMinimum(UUID company, UUID warehouseId, UUID itemId, Integer quantity);

    Optional<Photo> photo(UUID company, UUID itemId);
    void savePhoto(UUID company, UUID itemId, Photo photo, UUID by, Instant at);
    void deletePhoto(UUID company, UUID itemId);

    List<Option> works(PpeScope scope);
    boolean workReachable(PpeScope scope, UUID workId);
    List<Option> suppliers(UUID company, String search, int limit);
    /** Trava o cadastro do fornecedor e informa se está ativo; vazio quando não é da empresa. */
    Optional<Boolean> lockSupplier(UUID company, UUID supplierId);

    record Photo(UUID fileId, String contentType, int sizeBytes, String sha256) { }

    record Option(UUID id, String name) { }
}
