package vn.rmit.roomscanner.cp.identity.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;
import vn.rmit.roomscanner.cp.identity.domain.DuplicateIdentifierException;
import vn.rmit.roomscanner.cp.identity.domain.NewUserAccount;
import vn.rmit.roomscanner.cp.identity.dto.CountryOption;
import vn.rmit.roomscanner.cp.identity.dto.RegisterRequest;
import vn.rmit.roomscanner.cp.identity.dto.RegisterResponse;
import vn.rmit.roomscanner.cp.identity.error.ApiException;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.RoutingCacheRepository;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;
import vn.rmit.roomscanner.cp.identity.validation.IdentityFormats;
import vn.rmit.roomscanner.cp.identity.validation.IdentityFormats.PhoneNumber;

@Service
public class RegistrationService {
    private static final Logger log = LoggerFactory.getLogger(RegistrationService.class);
    private final AccountDirectoryRepository directory;
    private final AccountShardRegistry shards;
    private final UserAccountRepository accounts;
    private final RoutingCacheRepository routingCache;
    private final PasswordEncoder passwordEncoder;
    private final PassportCipher passportCipher;
    private final RouteRecovery recovery;
    private final ActivationEmailSender emailSender;    
    private final IdentitySettings settings;
    private final Clock clock = Clock.systemUTC();

    public RegistrationService(AccountDirectoryRepository directory, AccountShardRegistry shards,
            UserAccountRepository accounts, RoutingCacheRepository routingCache, PasswordEncoder passwordEncoder,
            PassportCipher passportCipher, RouteRecovery recovery, ActivationEmailSender emailSender,
            IdentitySettings settings) {
        this.directory = directory;
        this.shards = shards;
        this.accounts = accounts;
        this.routingCache = routingCache;
        this.passwordEncoder = passwordEncoder;
        this.passportCipher = passportCipher;
        this.recovery = recovery;
        this.emailSender = emailSender;
        this.settings = settings;
    }

    public List<CountryOption> countries() {
        return directory.listCountries();
    }

    public RegisterResponse register(RegisterRequest request) {
        String email = request.email().trim();
        String emailNormalized = IdentityFormats.normalizeEmail(email);
        PhoneNumber phone = IdentityFormats.parsePhone(request.phone()).orElseThrow();   // already validated
        String country = request.countryOfResidence().toUpperCase(Locale.ROOT);

        // CP-REG-S04 and CP-REG-U03: the country decides the shard, never the phone's dialing code.
        short shardId = directory.findShardForCountry(country).orElseThrow(() -> ApiException.fieldError(
                HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "countryOfResidence",
                "Select your country of residence from the list."));

        // Hash and encrypt before anything is written, so a failure here leaves nothing behind.
        UUID userId = UUID.randomUUID();
        NewUserAccount account = new NewUserAccount(userId, email, phone.dialCode(), phone.nationalNumber(), country,
                request.birthday(), passwordEncoder.encode(request.password()),
                passportCipher.encrypt(request.passportNumber()));
        ActivationTokens.Issued token = ActivationTokens.issue(userId);
        Instant expiresAt = clock.instant().plus(settings.activationTtl());

        try {
            directory.reservePending(userId, emailNormalized, phone.e164(), shardId);
        } catch (DuplicateIdentifierException duplicate) {
            // An abandoned PENDING reservation must not block the email or phone forever (review P1).
            if (!recovery.releaseAbandoned(emailNormalized, phone.e164())) {
                throw conflict(duplicate);
            }
            try {
                directory.reservePending(userId, emailNormalized, phone.e164(), shardId);
            } catch (DuplicateIdentifierException stillTaken) {
                throw conflict(stillTaken);
            }
        }

        AccountShard shard = shards.get(shardId);
        AtomicBoolean writesDone = new AtomicBoolean(false);
        try {
            shard.transaction().executeWithoutResult(status -> {
                // Cleanup claimed this user id first: our reservation is gone, so write nothing (review P1)
                if (!accounts.claimUserId(shard, userId, "REGISTRATION")) {
                    throw ApiException.unavailable("We could not create your account. Try again.");
                }
                accounts.insertPendingAccount(shard, account);
                accounts.insertActivationToken(shard, token.tokenId(), userId, token.hash(), expiresAt);
                writesDone.set(true);
            });
        } catch (RuntimeException shardFailure) {
            if (writesDone.get()) {
                // Failed at or after COMMIT: the account may already be on the shard. Keep the route PENDING so
                // the email and phone stay reserved; RouteRecovery reconciles it against this shard (review P1).
                log.warn("Shard commit outcome unknown for {}: {}", userId, shardFailure.getClass().getSimpleName());
                // Committed or rolled back: we cannot tell, so the message covers both (review P3).
                throw ApiException.unavailable("We could not confirm your registration. Wait a few minutes and "
                    + "check your email for an activation link, or request a new one. If nothing arrives, "
                    + "register again.");
            }
            // Failed before COMMIT: the transaction rolled back, so the reservation can be released.
            directory.deletePending(userId);
            if (shardFailure instanceof DataAccessException) {
                throw ApiException.unavailable("We could not create your account. Try again.");
            }
            throw shardFailure;
        }

        boolean routeLost = false;
        try {
            if (!directory.markActive(userId) && directory.findRoute(userId).isEmpty()) {
                routeLost = true;
            } else {
                routingCache.putEmailRoute(emailNormalized, shardId);
            }
        } catch (DataAccessException directoryFailure) {
            // The account is safe on its shard. Activation or a resend finishes the route (RouteRecovery).
            log.warn("Directory route left PENDING after the shard commit: {}",
                    directoryFailure.getClass().getSimpleName());
        }
        if (routeLost) {
            // The claim makes this unreachable; never report success for an account without its route (review P1)
            log.error("Directory route for {} disappeared after the shard commit; removing the account", userId);
            accounts.deleteAccount(shard, userId);
            throw ApiException.unavailable("We could not create your account. Try again.");
        }

        boolean emailSent = emailSender.send(email, token);
        return new RegisterResponse(userId.toString(), email, "PENDING_ACTIVATION", emailSent);
    }

    private static ApiException conflict(DuplicateIdentifierException duplicate) {
        return duplicate.field().equals("phone")
                ? ApiException.fieldError(HttpStatus.CONFLICT, "PHONE_ALREADY_IN_USE", "phone",
                        "This phone number is already registered.")
                : ApiException.fieldError(HttpStatus.CONFLICT, "EMAIL_ALREADY_IN_USE", "email",
                        "This email is already registered.");
    }
}
