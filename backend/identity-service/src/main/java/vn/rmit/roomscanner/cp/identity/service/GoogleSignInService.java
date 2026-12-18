package vn.rmit.roomscanner.cp.identity.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.config.SessionSettings;
import vn.rmit.roomscanner.cp.identity.domain.DirectoryRoute;
import vn.rmit.roomscanner.cp.identity.domain.DuplicateIdentifierException;
import vn.rmit.roomscanner.cp.identity.domain.GoogleIdentity;
import vn.rmit.roomscanner.cp.identity.domain.LoginAccount;
import vn.rmit.roomscanner.cp.identity.domain.NewGoogleAccount;
import vn.rmit.roomscanner.cp.identity.dto.GoogleExchangeRequest;
import vn.rmit.roomscanner.cp.identity.dto.GoogleRegisterRequest;
import vn.rmit.roomscanner.cp.identity.dto.GoogleRegistrationRequired;
import vn.rmit.roomscanner.cp.identity.dto.LoginResponse;
import vn.rmit.roomscanner.cp.identity.error.ApiException;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.LoginRepository;
import vn.rmit.roomscanner.cp.identity.repository.RoutingCacheRepository;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;
import vn.rmit.roomscanner.cp.identity.validation.IdentityFormats;
import vn.rmit.roomscanner.cp.identity.validation.IdentityFormats.PhoneNumber;

@Service
public class GoogleSignInService {
    private static final Logger log = LoggerFactory.getLogger(GoogleSignInService.class);

    private final GoogleIdentityVerifier google;
    private final GoogleRegistrationTokens registrationTokens;
    private final AccountDirectoryRepository directory;
    private final AccountShardRegistry shards;
    private final UserAccountRepository accounts;
    private final LoginRepository logins;
    private final RoutingCacheRepository routingCache;
    private final RouteRecovery recovery;
    private final AccessTokens accessTokens;
    private final PassportCipher passportCipher;
    private final Duration refreshTtl;

    public GoogleSignInService(GoogleIdentityVerifier google, GoogleRegistrationTokens registrationTokens,
            AccountDirectoryRepository directory, AccountShardRegistry shards, UserAccountRepository accounts,
            LoginRepository logins, RoutingCacheRepository routingCache, RouteRecovery recovery,
            AccessTokens accessTokens, PassportCipher passportCipher, SessionSettings settings) {
        this.google = google;
        this.registrationTokens = registrationTokens;
        this.directory = directory;
        this.shards = shards;
        this.accounts = accounts;
        this.logins = logins;
        this.routingCache = routingCache;
        this.recovery = recovery;
        this.accessTokens = accessTokens;
        this.passportCipher = passportCipher;
        this.refreshTtl = settings.session().refreshTtl();
    }

    //Signed in (an existing Google account) or a registration token (a new Google identity)
    public sealed interface ExchangeResult permits SignedIn, RegistrationRequired {}
    public record SignedIn(LoginResponse response) implements ExchangeResult {}
    public record RegistrationRequired(GoogleRegistrationRequired response) implements ExchangeResult {}

    public ExchangeResult exchange(GoogleExchangeRequest request) {
        GoogleIdentity identity = google.exchange(request.authorizationCode(), request.redirectUri());

        Optional<DirectoryRoute> route = directory.findRouteByGoogleSubject(identity.subject());
        if (route.isPresent()) {
            Optional<Short> shardId = recovery.resolveShard(route.get());
            if (shardId.isPresent()) {
                return new SignedIn(signIn(shards.get(shardId.get()), route.get().userId()));
            }
            // A PENDING route with no account behind it. A registration that stopped before its shard commit
            // is released once stale, under the same shard claim as local registration, and this identity
            // registers again. A registration still in progress keeps its route.
            if (!recovery.releaseIfAbandoned(route.get())) {
                Optional<DirectoryRoute> current = directory.findRouteByGoogleSubject(identity.subject());
                Optional<Short> committed = current.flatMap(recovery::resolveShard);
                if (committed.isPresent()) {
                    return new SignedIn(signIn(shards.get(committed.get()), current.get().userId()));
                }
                throw ApiException.unavailable("Your Google account is still being set up. Try again in a few minutes.");
            }
        }

        // Contract HTTP-04: an email that already belongs to another account is a conflict, never a merge.
        if (directory.findRouteByEmail(IdentityFormats.normalizeEmail(identity.email())).isPresent()) {
            throw emailInUse();
        }
        GoogleRegistrationTokens.Issued token = registrationTokens.issue(identity);
        return new RegistrationRequired(GoogleRegistrationRequired.of(token.token(), token.expiresAt(),
                identity.email(), identity.name()));
    }

    public LoginResponse register(GoogleRegisterRequest request) {
        GoogleIdentity identity = registrationTokens.read(request.registrationToken())
                .orElseThrow(() -> ApiException.of(HttpStatus.UNAUTHORIZED, "GOOGLE_REGISTRATION_EXPIRED",
                        "Your Google sign-in expired. Sign in with Google again."));
        String email = identity.email().trim();
        String emailNormalized = IdentityFormats.normalizeEmail(email);
        PhoneNumber phone = IdentityFormats.parsePhone(request.phone()).orElseThrow();   // already validated
        String country = request.countryOfResidence().toUpperCase(Locale.ROOT);

        // CP-REG-U03: the country of residence decides the shard.
        short shardId = directory.findShardForCountry(country).orElseThrow(() -> ApiException.fieldError(
                HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "countryOfResidence",
                "Select your country of residence from the list."));

        UUID userId = UUID.randomUUID();
        NewGoogleAccount account = new NewGoogleAccount(userId, email, phone.dialCode(), phone.nationalNumber(),
                country, request.birthday(), identity.name(), identity.subject(),
                passportCipher.encrypt(request.passportNumber()));
        reserve(userId, emailNormalized, phone.e164(), shardId, identity.subject());

        AccountShard shard = shards.get(shardId);
        AtomicBoolean writesDone = new AtomicBoolean(false);
        try {
            shard.transaction().executeWithoutResult(status -> {
                if (!accounts.claimUserId(shard, userId, "REGISTRATION")) {
                    throw ApiException.unavailable("We could not create your account. Try again.");
                }
                accounts.insertGoogleAccount(shard, account, Instant.now());
                writesDone.set(true);
            });
        } catch (RuntimeException shardFailure) {
            if (writesDone.get()) {
                // Same rule as RegistrationService: the outcome is unknown, so the route stays PENDING and
                // RouteRecovery finishes it on the next Google sign-in.
                log.warn("Shard commit outcome unknown for {}: {}", userId, shardFailure.getClass().getSimpleName());
                throw ApiException.unavailable("We could not confirm your registration. Sign in with Google "
                        + "again in a few minutes.");
            }
            directory.deletePending(userId);
            if (shardFailure instanceof DataAccessException) {
                throw ApiException.unavailable("We could not create your account. Try again.");
            }
            throw shardFailure;
        }

        try {
            directory.markActive(userId);
            routingCache.putEmailRoute(emailNormalized, shardId);
        } catch (DataAccessException directoryFailure) {
            // The account is safe on its shard; the next Google sign-in finishes the route (RouteRecovery).
            log.warn("Directory route left PENDING after the shard commit: {}",
                    directoryFailure.getClass().getSimpleName());
        }
        return signIn(shard, userId);
    }

    private void reserve(UUID userId, String emailNormalized, String phoneE164, short shardId, String subject) {
        try {
            directory.reservePendingGoogle(userId, emailNormalized, phoneE164, shardId, subject);
        } catch (DuplicateIdentifierException duplicate) {
            // An abandoned PENDING reservation must not block the email or phone forever (as in RegistrationService)
            if (duplicate.field().equals("google") || !recovery.releaseAbandoned(emailNormalized, phoneE164)) {
                throw conflict(duplicate);
            }
            try {
                directory.reservePendingGoogle(userId, emailNormalized, phoneE164, shardId, subject);
            } catch (DuplicateIdentifierException stillTaken) {
                throw conflict(stillTaken);
            }
        }
    }

    //A new session for an SSO account: no password and no lockout counter, Google already authenticated the user
    private LoginResponse signIn(AccountShard shard, UUID userId) {
        return shard.transaction().execute(status -> {
            LoginAccount account = logins.lockByUserId(shard, userId).orElseThrow(() -> ApiException.unavailable(
                    "Your Google account is still being set up. Try again in a few minutes."));
            if (!account.isActive()) {
                throw ApiException.of(HttpStatus.FORBIDDEN, "ACCOUNT_DISABLED", "This account is disabled.");
            }
            UUID sessionId = UUID.randomUUID();
            RefreshTokens.Issued refresh = RefreshTokens.issue(shard.shardId(), sessionId);
            Instant refreshExpiresAt = logins.insertSession(shard, sessionId, userId, refresh.hash(), refreshTtl)
                    .toInstant();
            AccessTokens.Issued access = accessTokens.issue(userId, account.role(), sessionId,
                    account.googleSubject());
            return LoginResponse.bearer(new LoginResponse.Customer(userId, account.role(), account.email()),
                    access.token(), access.expiresAt(), refresh.value(), refreshExpiresAt);
        });
    }

    private static ApiException emailInUse() {
        return ApiException.fieldError(HttpStatus.CONFLICT, "EMAIL_ALREADY_IN_USE", "email",
                "This email is already registered. Sign in with your password instead.");
    }

    private static ApiException conflict(DuplicateIdentifierException duplicate) {
        return switch (duplicate.field()) {
            case "phone" -> ApiException.fieldError(HttpStatus.CONFLICT, "PHONE_ALREADY_IN_USE", "phone",
                    "This phone number is already registered.");
            case "google" -> ApiException.of(HttpStatus.CONFLICT, "GOOGLE_ACCOUNT_ALREADY_REGISTERED",
                    "This Google account is already registered. Sign in with Google.");
            default -> emailInUse();
        };
    }
}
