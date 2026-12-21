package com.renovar.canteiro.io.platform.subscription.application;

/** Aviso autêntico do gateway que não muda a situação de nenhuma cobrança da plataforma. */
public class PaymentGatewayEventIgnoredException extends PaymentGatewayException {

    public PaymentGatewayEventIgnoredException(String eventType) {
        super("Aviso do gateway sem efeito na cobrança: " + eventType);
    }
}
