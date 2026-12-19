package vn.rmit.roomscanner.cp.identity.controller;

import java.util.List;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import vn.rmit.roomscanner.cp.identity.dto.ActivateRequest;
import vn.rmit.roomscanner.cp.identity.dto.ActivateResponse;
import vn.rmit.roomscanner.cp.identity.dto.CountryOption;
import vn.rmit.roomscanner.cp.identity.dto.DataResponse;
import vn.rmit.roomscanner.cp.identity.dto.GoogleExchangeRequest;
import vn.rmit.roomscanner.cp.identity.dto.GoogleRegisterRequest;
import vn.rmit.roomscanner.cp.identity.dto.LoginRequest;
import vn.rmit.roomscanner.cp.identity.dto.LoginResponse;
import vn.rmit.roomscanner.cp.identity.dto.RefreshTokenRequest;
import vn.rmit.roomscanner.cp.identity.dto.RegisterRequest;
import vn.rmit.roomscanner.cp.identity.dto.RegisterResponse;
import vn.rmit.roomscanner.cp.identity.dto.ResendActivationRequest;
import vn.rmit.roomscanner.cp.identity.dto.ResendActivationResponse;
import vn.rmit.roomscanner.cp.identity.service.ActivationService;
import vn.rmit.roomscanner.cp.identity.service.GoogleSignInService;
import vn.rmit.roomscanner.cp.identity.service.LoginService;
import vn.rmit.roomscanner.cp.identity.service.RegistrationService;
import vn.rmit.roomscanner.cp.identity.service.ResendActivationService;
import vn.rmit.roomscanner.cp.identity.service.SessionService;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final RegistrationService registration;
    private final ActivationService activation;
    private final ResendActivationService resendActivation;
    private final LoginService login;
    private final SessionService sessions;
    private final GoogleSignInService google;

    public AuthController(RegistrationService registration, ActivationService activation,
            ResendActivationService resendActivation, LoginService login, SessionService sessions,
            GoogleSignInService google) {
        this.registration = registration;
        this.activation = activation;
        this.resendActivation = resendActivation;
        this.login = login;
        this.sessions = sessions;
        this.google = google;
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

    //HTTP-03
    @PostMapping("/login")
    public DataResponse<LoginResponse> login(@Valid @RequestBody LoginRequest request) {
        return new DataResponse<>(login.login(request));
    }

    //HTTP-04 step 1: 200 with the HTTP-03 body for an existing Google account, 202 for a new Google identity
    @PostMapping("/google/exchange")
    public ResponseEntity<DataResponse<?>> googleExchange(@Valid @RequestBody GoogleExchangeRequest request) {
        return switch (google.exchange(request)) {
            case GoogleSignInService.SignedIn signedIn ->
                    ResponseEntity.ok(new DataResponse<>(signedIn.response()));
            case GoogleSignInService.RegistrationRequired required ->
                    ResponseEntity.status(HttpStatus.ACCEPTED).body(new DataResponse<>(required.response()));
        };
    }

    //HTTP-04 step 2: create the Google account with the missing details, then sign in
    @PostMapping("/google/register")
    @ResponseStatus(HttpStatus.CREATED)
    public DataResponse<LoginResponse> googleRegister(@Valid @RequestBody GoogleRegisterRequest request) {
        return new DataResponse<>(google.register(request));
    }
    
    //HTTP-05
    @PostMapping("/refresh")
    public DataResponse<LoginResponse> refresh(@Valid @RequestBody RefreshTokenRequest request) {
        return new DataResponse<>(sessions.refresh(request.refreshToken()));
    }

    //HTTP-06
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void logout(@Valid @RequestBody RefreshTokenRequest request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        sessions.logout(request.refreshToken(), authorization);
    }
}