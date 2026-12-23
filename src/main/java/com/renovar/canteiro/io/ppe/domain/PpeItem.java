package com.renovar.canteiro.io.ppe.domain;

import java.util.List;
import java.util.UUID;

public record PpeItem(UUID id, String name, PpeKind kind, PpeDeliveryUnit deliveryUnit, boolean hasCa, boolean mustReturn,
                      Integer replacementDays, boolean active, long version, List<Size> sizes, List<Minimum> minimums, UUID photoId) {
    public PpeItem(UUID id, String name, PpeKind kind, PpeDeliveryUnit deliveryUnit, boolean hasCa, boolean mustReturn,
                   Integer replacementDays, boolean active, long version, List<Size> sizes, List<Minimum> minimums) {
        this(id, name, kind, deliveryUnit, hasCa, mustReturn, replacementDays, active, version, sizes, minimums, null);
    }

    /** Item sem tamanho tem um único Size com label nulo. */
    public record Size(UUID id, String label, boolean active) { }

    public record Minimum(UUID warehouseId, int quantity) { }
}
