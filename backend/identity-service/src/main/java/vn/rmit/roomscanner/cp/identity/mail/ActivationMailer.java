package vn.rmit.roomscanner.cp.identity.mail;

import java.util.UUID;

public interface ActivationMailer {
    boolean sendActivation(String toEmail, String activationLink, UUID tokenId);
}