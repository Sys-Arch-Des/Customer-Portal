package vn.rmit.roomscanner.cp.payment.fx;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import vn.rmit.roomscanner.cp.payment.config.PaymentProperties;

/**
 * Reads Vietcombank's public rate list. CP takes the {@code Transfer} rate, the price at which the bank buys USD by
 * transfer: the USD a customer pays then converts back to at least the VND the property quoted.
 */
@Component
public class VietcombankRates {

    /** A failed read: no answer, an unreadable list or no positive rate for the currency. */
    public static final class Unavailable extends RuntimeException {
        Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final RestClient http;
    private final PaymentProperties.Vietcombank settings;

    public VietcombankRates(@Qualifier("vietcombankRestClient") RestClient vietcombankRestClient,
                            PaymentProperties properties) {
        this.http = vietcombankRestClient;
        this.settings = properties.fx().vietcombank();
    }

    public boolean enabled() {
        return settings.enabled();
    }

    /** VND for 1 unit of {@code currency}, or empty when the list has no such row. */
    public Optional<BigDecimal> vndPer(String currency) {
        byte[] body;
        try {
            body = http.get().uri(settings.url()).retrieve().body(byte[].class);
        } catch (RestClientException failure) {
            throw new Unavailable("Vietcombank rates got no answer", failure);
        }
        if (body == null) {
            throw new Unavailable("Vietcombank rates sent an empty reply", null);
        }
        return parse(body, currency);
    }

    static Optional<BigDecimal> parse(byte[] xml, String currency) {
        NodeList rows;
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            // The list is plain XML: no DOCTYPE, no external entities.
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setExpandEntityReferences(false);
            rows = factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml)).getElementsByTagName("Exrate");
        } catch (Exception unreadable) {
            throw new Unavailable("Vietcombank rates are not readable XML", unreadable);
        }
        for (int i = 0; i < rows.getLength(); i++) {
            Element row = (Element) rows.item(i);
            if (!currency.equals(row.getAttribute("CurrencyCode").trim())) {
                continue;
            }
            String transfer = row.getAttribute("Transfer").replace(",", "").trim();
            try {
                BigDecimal rate = new BigDecimal(transfer);
                if (rate.signum() <= 0) {
                    throw new Unavailable("Vietcombank " + currency + " transfer rate is not positive", null);
                }
                return Optional.of(rate);
            } catch (NumberFormatException unreadable) {
                throw new Unavailable("Vietcombank " + currency + " transfer rate is '" + transfer + "'",
                        unreadable);
            }
        }
        return Optional.empty();
    }

    static Optional<BigDecimal> parse(String xml, String currency) {
        return parse(xml.getBytes(StandardCharsets.UTF_8), currency);
    }
}
