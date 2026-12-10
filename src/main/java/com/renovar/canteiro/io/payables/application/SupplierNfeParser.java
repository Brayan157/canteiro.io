package com.renovar.canteiro.io.payables.application;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

final class SupplierNfeParser {
    private static final String NAMESPACE = "http://www.portalfiscal.inf.br/nfe";

    private SupplierNfeParser() { }

    static Invoice parse(byte[] xml) {
        try {
            var factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            var root = builder.parse(new ByteArrayInputStream(xml)).getDocumentElement();
            if (!matches(root, "nfeProc") || !root.getAttribute("versao").equals("4.00")) throw invalid();

            var invoice = required(required(root, "NFe"), "infNFe");
            var protocol = required(required(root, "protNFe"), "infProt");
            var identity = required(invoice, "ide");
            String id = invoice.getAttribute("Id");
            String key = value(protocol, "chNFe");
            String number = value(identity, "nNF");
            String issuer = document(required(invoice, "emit"));
            LocalDate issuedOn = OffsetDateTime.parse(value(identity, "dhEmi")).toLocalDate();
            if (!invoice.getAttribute("versao").equals("4.00") || !value(identity, "mod").equals("55")
                    || !value(identity, "tpAmb").equals("1") || !value(protocol, "tpAmb").equals("1")
                    || !List.of("100", "150").contains(value(protocol, "cStat"))
                    || !value(protocol, "nProt").matches("[0-9]{15}") || !id.equals("NFe" + key)
                    || !key.matches("[0-9]{44}") || !number.matches("[0-9]{1,9}") || !validDigit(key)
                    || !key.substring(6, 20).equals("0".repeat(14 - issuer.length()) + issuer)
                    || !key.substring(20, 22).equals("55")
                    || Integer.parseInt(key.substring(25, 34)) != Integer.parseInt(number)
                    || Integer.parseInt(key.substring(2, 4)) != issuedOn.getYear() % 100
                    || Integer.parseInt(key.substring(4, 6)) != issuedOn.getMonthValue()) {
                throw invalid();
            }
            return new Invoice(key, number, issuedOn, issuer, document(required(invoice, "dest")), installments(invoice));
        } catch (SAXException | IOException | DateTimeParseException exception) {
            throw invalid();
        } catch (ParserConfigurationException exception) {
            throw new IllegalStateException("Secure XML parser could not be configured", exception);
        }
    }

    private static List<Installment> installments(Element invoice) {
        var billing = child(invoice, "cobr");
        if (billing == null) return List.of();
        List<Installment> installments = new ArrayList<>();
        for (var node = billing.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!matches(node, "dup")) continue;
            var item = (Element) node;
            String amount = value(item, "vDup");
            if (!amount.matches("[0-9]{1,13}\\.[0-9]{2}") || installments.size() >= 100) throw invalid();
            var decimal = new BigDecimal(amount);
            if (decimal.signum() <= 0) throw invalid();
            installments.add(new Installment(LocalDate.parse(value(item, "dVenc")), decimal));
        }
        return List.copyOf(installments);
    }

    private static String document(Element party) {
        var cnpj = child(party, "CNPJ");
        var cpf = child(party, "CPF");
        if (cnpj != null && cpf == null && cnpj.getTextContent().matches("[0-9]{14}")) return cnpj.getTextContent();
        if (cpf != null && cnpj == null && cpf.getTextContent().matches("[0-9]{11}")) return cpf.getTextContent();
        throw invalid();
    }

    private static boolean validDigit(String accessKey) {
        int sum = 0;
        for (int index = 42; index >= 0; index--) {
            sum += (accessKey.charAt(index) - '0') * (2 + (42 - index) % 8);
        }
        int digit = 11 - sum % 11;
        return accessKey.charAt(43) - '0' == (digit > 9 ? 0 : digit);
    }

    private static boolean matches(Node node, String name) {
        return node instanceof Element && name.equals(node.getLocalName()) && NAMESPACE.equals(node.getNamespaceURI());
    }

    private static Element child(Element parent, String name) {
        Element found = null;
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (!matches(node, name)) continue;
            if (found != null) throw invalid();
            found = (Element) node;
        }
        return found;
    }

    private static Element required(Element parent, String name) {
        var element = child(parent, name);
        if (element == null) throw invalid();
        return element;
    }

    private static String value(Element parent, String name) {
        var element = required(parent, name);
        for (var node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element) throw invalid();
        }
        return element.getTextContent().strip();
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid processed NF-e 4.00 model 55 XML or unsupported fiscal profile");
    }

    record Invoice(String accessKey, String number, LocalDate issuedOn, String issuerDocument,
                   String recipientDocument, List<Installment> installments) { }

    record Installment(LocalDate dueOn, BigDecimal amount) { }
}
