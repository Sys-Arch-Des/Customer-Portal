package vn.rmit.roomscanner.cp.identity.dto;

import java.time.LocalDate;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import vn.rmit.roomscanner.cp.identity.validation.ValidEmail;
import vn.rmit.roomscanner.cp.identity.validation.ValidPassword;
import vn.rmit.roomscanner.cp.identity.validation.ValidPhone;


public record  RegisterRequest (
    @NotBlank(message = "Enter your email.") @ValidEmail String email,
    @NotBlank(message = "Enter your phone number.") @ValidPhone String phone,
    @NotBlank(message = "Select your country of residence.")

    @Pattern(regexp = "[A-Za-z]{2}", message = "Select your country of residence from the list.") String countryOfResidence,
    @NotNull(message = "Enter your birthday.") LocalDate birthday,
    @NotNull(message = "Enter a password.") @ValidPassword String password,

    @Size(max = 20, message = "Passport number has at most 20 characters.")
    @Pattern(regexp = "[A-Za-z0-9]*", message = "Passport number uses letters and digits only.")
        String passportNumber) {}

