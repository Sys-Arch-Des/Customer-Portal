package vn.rmit.roomscanner.cp.identity.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import vn.rmit.roomscanner.cp.identity.dto.ActivateRequest;
import vn.rmit.roomscanner.cp.identity.dto.ActivateResponse;
import vn.rmit.roomscanner.cp.identity.dto.CountryOption;
import vn.rmit.roomscanner.cp.identity.dto.DataResponse;
import vn.rmit.roomscanner.cp.identity.dto.RegisterRequest;
import vn.rmit.roomscanner.cp.identity.dto.RegisterResponse;
import vn.rmit.roomscanner.cp.identity.service.ActivationService;
import vn.rmit.roomscanner.cp.identity.service.RegistrationService;
import vn.rmit.roomscanner.cp.identity.dto.ResendActivationRequest;
import vn.rmit.roomscanner.cp.identity.dto.ResendActivationResponse;
import vn.rmit.roomscanner.cp.identity.service.ResendActivationService;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final RegistrationService registration;
    private final ActivationService activation;
    private final ResendActivationService resendActivation;

    public AuthController(RegistrationService registration, ActivationService activation,
            ResendActivationService resendActivation) {
        this.registration = registration;
        this.activation = activation;
        this.resendActivation = resendActivation;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public DataResponse<RegisterResponse> register(@Valid @RequestBody RegisterRequest request) {
        return new DataResponse<>(registration.register(request));
    }

    @PostMapping("/activate")
    public DataResponse<ActivateResponse> activate(@Valid @RequestBody ActivateRequest request) {
        return new DataResponse<>(activation.activate(request.activationToken()));
    }

    @PostMapping("/resend-activation")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public DataResponse<ResendActivationResponse> resendActivation(
            @Valid @RequestBody ResendActivationRequest request) {
        resendActivation.resend(request.email());
        return new DataResponse<>(ResendActivationResponse.ACCEPTED);
    }

    @GetMapping("/countries")
    public DataResponse<List<CountryOption>> countries() {
        return new DataResponse<>(registration.countries());
    }
}
