package com.renovar.canteiro.io.ppe.domain;

import java.util.UUID;

/** Lugar físico do estoque, fora de obra ou dentro de uma. Não define de quem é o custo do material. */
public record Warehouse(UUID id, String name, UUID workId, String workName, boolean active, long version) { }
