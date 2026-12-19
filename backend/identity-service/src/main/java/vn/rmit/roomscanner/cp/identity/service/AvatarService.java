package vn.rmit.roomscanner.cp.identity.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.config.CloudinarySettings;
import vn.rmit.roomscanner.cp.identity.config.CloudinarySettings.Credentials;
import vn.rmit.roomscanner.cp.identity.domain.DirectoryRoute;
import vn.rmit.roomscanner.cp.identity.dto.AvatarUploadSignature;
import vn.rmit.roomscanner.cp.identity.dto.CustomerProfileResponse;
import vn.rmit.roomscanner.cp.identity.dto.SaveAvatarRequest;
import vn.rmit.roomscanner.cp.identity.error.ApiException;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;

@Service
public class AvatarService {
    static final String TRANSFORMATION = "c_fill,h_256,w_256,q_auto";
    static final String ALLOWED_FORMATS = "jpg,png,webp";
    static final long MAX_BYTES = 5L * 1024 * 1024;

    private final Optional<Credentials> credentials;
    private final String folder;
    private final AccountDirectoryRepository directory;
    private final AccountShardRegistry shards;
    private final UserAccountRepository accounts;
    private final Clock clock = Clock.systemUTC();

    public AvatarService(CloudinarySettings settings, AccountDirectoryRepository directory,
            AccountShardRegistry shards, UserAccountRepository accounts) {
        this.credentials = settings.credentials();   // a malformed CLOUDINARY_URL stops Identity at startup
        this.folder = settings.folder();
        this.directory = directory;
        this.shards = shards;
        this.accounts = accounts;
    }

    public AvatarUploadSignature signUpload(AccessTokens.Claims claims) {
        Credentials cloud = configured();
        long timestamp = clock.instant().getEpochSecond();
        String publicId = publicIdFor(claims.userId());
        Map<String, String> params = new TreeMap<>();   // Cloudinary signs the parameters in name order
        params.put("allowed_formats", ALLOWED_FORMATS);
        params.put("invalidate", "true");
        params.put("overwrite", "true");
        params.put("public_id", publicId);
        params.put("timestamp", Long.toString(timestamp));
        params.put("transformation", TRANSFORMATION);
        String toSign = params.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining("&"));
        return new AvatarUploadSignature("https://api.cloudinary.com/v1_1/" + cloud.cloudName() + "/image/upload",
                cloud.apiKey(), timestamp, sha1Hex(toSign + cloud.apiSecret()), publicId, TRANSFORMATION,
                ALLOWED_FORMATS, true, true, MAX_BYTES);
    }

    public CustomerProfileResponse save(AccessTokens.Claims claims, SaveAvatarRequest request) {
        Credentials cloud = configured();
        UUID userId = claims.userId();
        // Only this customer's own image, and only a response Cloudinary really signed
        String expected = sha1Hex("public_id=" + request.publicId() + "&version=" + request.version()
                + cloud.apiSecret());
        boolean signed = MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                request.signature().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII));
        if (!publicIdFor(userId).equals(request.publicId()) || !signed) {
            throw ApiException.of(HttpStatus.BAD_REQUEST, "AVATAR_INVALID", "Upload failed. Try again.");
        }
        // The version in the path changes on every upload, so browsers never show the old image (CP-PBI-024-AC04)
        String avatarUrl = "https://res.cloudinary.com/" + cloud.cloudName() + "/image/upload/v" + request.version()
                + "/" + request.publicId() + "." + request.format();

        DirectoryRoute route = directory.findRoute(userId).orElseThrow(AccessTokenGuard::unauthenticated);
        if (!route.isActive()) {
            throw ApiException.unavailable("Your account is being updated. Try again in a moment.");
        }
        AccountShard shard = shards.get(route.shardId());
        if (!accounts.updateAvatar(shard, userId, avatarUrl)) {
            // The account moved shard while this request waited for it
            throw ApiException.unavailable("Your account is being updated. Try again in a moment.");
        }
        return accounts.findProfile(shard, userId)
                .map(CustomerProfileResponse::of)
                .orElseThrow(AccessTokenGuard::unauthenticated);
    }

    private String publicIdFor(UUID userId) {
        return folder + "/" + userId;
    }

    private Credentials configured() {
        return credentials.orElseThrow(() -> ApiException.of(HttpStatus.SERVICE_UNAVAILABLE,
                "AVATAR_UPLOAD_UNAVAILABLE", "Avatar upload is not available right now."));
    }

    static String sha1Hex(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-1").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is not available", e);
        }
    }
}
