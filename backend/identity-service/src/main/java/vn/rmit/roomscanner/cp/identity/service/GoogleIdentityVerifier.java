package vn.rmit.roomscanner.cp.identity.service;

import vn.rmit.roomscanner.cp.identity.domain.GoogleIdentity;

public interface GoogleIdentityVerifier {
    GoogleIdentity exchange(String authorizationCode, String redirectUri);
}