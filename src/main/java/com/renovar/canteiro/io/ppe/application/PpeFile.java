package com.renovar.canteiro.io.ppe.application;

/** Arquivo privado pronto para a resposta. Sem nome quando é só para mostrar na tela. */
public record PpeFile(byte[] bytes, String contentType, String filename) { }
