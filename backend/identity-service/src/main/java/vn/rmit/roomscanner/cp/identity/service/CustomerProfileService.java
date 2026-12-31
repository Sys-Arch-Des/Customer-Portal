package vn.rmit.roomscanner.cp.identity.service;

import java.util.Locale;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.domain.CustomerProfile;
import vn.rmit.roomscanner.cp.identity.domain.DirectoryRoute;
import vn.rmit.roomscanner.cp.identity.domain.DuplicateIdentifierException;
import vn.rmit.roomscanner.cp.identity.domain.ProfileChanges;
import vn.rmit.roomscanner.cp.identity.dto.CustomerProfileResponse;
import vn.rmit.roomscanner.cp.identity.dto.UpdateProfileRequest;
import vn.rmit.roomscanner.cp.identity.error.ApiException;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;
import vn.rmit.roomscanner.cp.identity.validation.IdentityFormats;
import vn.rmit.roomscanner.cp.identity.validation.IdentityFormats.PhoneNumber;

@Service
public class CustomerProfileService {
    private static final Logger log = LoggerFactory.getLogger(CustomerProfileService.class);
    private final AccountDirectoryRepository directory;
    private final AccountShardRegistry shards;
    private final UserAccountRepository accounts;
    private final PassportCipher passportCipher;
    private final AccountMigrationService migration;
    private final RouteRecovery recovery;


    public CustomerProfileService(AccountDirectoryRepository directory, AccountShardRegistry shards,
            UserAccountRepository accounts, PassportCipher passportCipher, AccountMigrationService migration,
            RouteRecovery recovery) {
        this.directory = directory;
        this.shards = shards;
        this.accounts = accounts;
        this.passportCipher = passportCipher;
        this.migration = migration;
        this.recovery = recovery;
    }

    //Reads only the account's own shard, found through the directory
    public CustomerProfileResponse me(AccessTokens.Claims claims) {
        return directory.findRoute(claims.userId())
                .flatMap(route -> accounts.findProfile(shards.get(route.shardId()), claims.userId()))
                .map(CustomerProfileResponse::of)
                .orElseThrow(AccessTokenGuard::unauthenticated);
    }

    //Current email for service-to-service use. 503 while a move between shards hides the row, never 404.
    public String email(UUID userId) {
        DirectoryRoute route = directory.findRoute(userId).orElseThrow(() -> ApiException.of(
                HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "This customer does not exist."));
        return accounts.findProfile(shards.get(route.shardId()), userId)
                .map(CustomerProfile::email)
                .orElseThrow(() -> ApiException.unavailable("This account is being updated. Try again in a moment."));
    }

    //HTTP-07 PATCH (CP-PROFILE-S01, U01): saves the permitted fields on the account's shard and returns the saved account
    public CustomerProfileResponse update(AccessTokens.Claims claims, UpdateProfileRequest request) {
        UUID userId = claims.userId();
        PhoneNumber phone = IdentityFormats.parsePhone(request.phone()).orElseThrow();   // already validated
        String country = request.countryOfResidence().toUpperCase(Locale.ROOT);
        DirectoryRoute found = directory.findRoute(userId).orElseThrow(AccessTokenGuard::unauthenticated);
        // A move that is still running answers 503. One that stopped is finished or undone first (review P2).
        DirectoryRoute route = recovery.settleMigration(found).orElseThrow(() ->
                ApiException.unavailable("Your account is being updated. Try again in a moment."));
                
        AccountShard shard = shards.get(route.shardId());
        CustomerProfile current = accounts.findProfile(shard, userId)
                .orElseThrow(AccessTokenGuard::unauthenticated);

        // Existing Thai residents may keep their country without selecting it for a new account or move.
        short targetShardId = country.equals(current.countryOfResidence()) ? route.shardId()
                : directory.findShardForCountry(country).orElseThrow(() -> ApiException.fieldError(
                        HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "countryOfResidence",
                        "Select your country of residence from the list."));

        // Encrypt before anything is written, so a failure here leaves nothing behind
        String passport = request.passportNumber();
        boolean keepPassport = passport == null;
        ProfileChanges changes = new ProfileChanges(phone.dialCode(), phone.nationalNumber(), country,
                request.birthday(), name(request.displayName(), current.displayName()), keepPassport, keepPassport ? null : passportCipher.encrypt(passport));

        String oldPhone = current.phoneDialCode() + current.phoneNumber();
        if (targetShardId != route.shardId()) {
            // CP-PROFILE-U02: the country decides the shard, so the whole account moves
            try {
                migration.migrate(userId, current.email(), route.shardId(), targetShardId, oldPhone, changes);
            } catch (DuplicateIdentifierException duplicate) {
                throw phoneInUse();
            }
            return accounts.findProfile(shards.get(targetShardId), userId)
                    .map(CustomerProfileResponse::of)
                    .orElseThrow(AccessTokenGuard::unauthenticated);
        }

        boolean phoneChanged = !oldPhone.equals(phone.e164());
        if (phoneChanged) {
            // Only one writer can reserve a change from the phone read on the shard.
            try {
                if (!directory.updatePhone(userId, oldPhone, phone.e164())) {
                    throw ApiException.unavailable("Your account is being updated. Try again in a moment.");
                }
            } catch (DuplicateIdentifierException duplicate) {
                throw phoneInUse();
            }
        }

        try {
            if (!accounts.updateProfile(shard, userId, current.countryOfResidence(), changes)) {
                // A concurrent move can change the country even when the shard stays the same.
                throw ApiException.unavailable("Your account is being updated. Try again in a moment.");
            }
        } catch (RuntimeException shardFailure) {
            if (phoneChanged) {
                // Give the old phone back, so phone login still finds the account
                try {
                    if (!directory.updatePhone(userId, phone.e164(), oldPhone)) {
                        log.warn("Directory phone reservation changed for {}", userId);
                    }
                } catch (RuntimeException rollbackFailure) {
                    log.error("Could not restore the directory phone for {}: {}", userId,
                            rollbackFailure.getClass().getSimpleName());
                }
            }
            throw shardFailure;
        }

        return accounts.findProfile(shard, userId)
                .map(CustomerProfileResponse::of)
                .orElseThrow(AccessTokenGuard::unauthenticated);
    }

    //null keeps the saved name, a blank one removes it
    private static String name(String requested, String saved) {
        if (requested == null) {
            return saved;
        }
        return requested.isBlank() ? null : requested.strip();
    }

    private static ApiException phoneInUse() {
        return ApiException.fieldError(HttpStatus.CONFLICT, "PHONE_ALREADY_IN_USE", "phone",
                "This phone number is already registered.");
    }
}