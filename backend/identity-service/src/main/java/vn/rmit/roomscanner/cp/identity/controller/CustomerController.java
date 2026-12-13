package vn.rmit.roomscanner.cp.identity.controller;

import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.identity.dto.CustomerProfileResponse;
import vn.rmit.roomscanner.cp.identity.dto.DataResponse;
import vn.rmit.roomscanner.cp.identity.service.AccessTokenGuard;
import vn.rmit.roomscanner.cp.identity.service.CustomerProfileService;

@RestController
@RequestMapping("/api/v1/customers")
public class CustomerController {
    private final AccessTokenGuard guard;
    private final CustomerProfileService profiles;

    public CustomerController(AccessTokenGuard guard, CustomerProfileService profiles) {
        this.guard = guard;
        this.profiles = profiles;
    }

    //HTTP-07 GET. A revoked or expired access JWE gets 401 (CP-LOGIN-M03).
    @GetMapping("/me")
    public DataResponse<CustomerProfileResponse> me(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return new DataResponse<>(profiles.me(guard.authenticate(authorization)));
    }
}