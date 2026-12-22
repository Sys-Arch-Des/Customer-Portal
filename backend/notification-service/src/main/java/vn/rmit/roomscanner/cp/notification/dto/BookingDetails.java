package vn.rmit.roomscanner.cp.notification.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Currency;
import java.util.Map;
import java.util.UUID;

//Booking data shown in a notification. {@code totalMinor} is in minor units (12000 USD is 120.00 USD).
public record BookingDetails(String bookingId, UUID customerId, String customerEmail, String providerName,
                             LocalDate checkIn, LocalDate checkOut, long totalMinor, String currency){
    //Values of the {@code {{...}}} placeholders in the booking templates. 
    public Map<String, String> templateValues() {
        return Map.of(
                "bookingId", bookingId,
                "providerName", providerName,
                "checkIn", checkIn.toString(),
                "checkOut", checkOut.toString(),
                "total", total());
    }

    private String total() {
        int decimals = Currency.getInstance(currency).getDefaultFractionDigits();
        return BigDecimal.valueOf(totalMinor, decimals).toPlainString() + " " + currency;
    }

}
