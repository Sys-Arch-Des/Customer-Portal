package vn.rmit.roomscanner.cp.booking.controller;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Envelope;
import vn.rmit.roomscanner.cp.booking.repository.BookingDetailsRepository;
import vn.rmit.roomscanner.cp.booking.repository.BookingDetailsRepository.Details;

@RestController
public class BookingDetailsController {
    private final BookingDetailsRepository orders;

    public BookingDetailsController(BookingDetailsRepository orders) {
        this.orders = orders;
    }

    @GetMapping("/api/v1/bookings/{orderId}")
    public Envelope<Details> get(@RequestHeader HttpHeaders headers, @PathVariable String orderId) {
        UUID customer = BookingController.customer(headers);
        UUID id;
        try {
            id = UUID.fromString(orderId);
        } catch (IllegalArgumentException invalid) {
            throw BookingException.invalid("orderId", "Use the order ID returned at checkout.");
        }
        return new Envelope<>(orders.find(customer, id).orElseThrow(() ->
                new BookingException(HttpStatus.NOT_FOUND, "BOOKING_NOT_FOUND", "Booking not found.")));
    }
}
