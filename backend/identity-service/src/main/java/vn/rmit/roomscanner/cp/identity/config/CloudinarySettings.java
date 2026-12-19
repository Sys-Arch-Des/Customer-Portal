package vn.rmit.roomscanner.cp.identity.config;

import java.net.URI;
import java.util.Optional;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cp.identity.cloudinary")
public record CloudinarySettings(String url, String folder) {
    public Optional<Credentials> credentials() {
        if (url == null || url.isBlank()) {
            return Optional.empty();
        }
        URI uri = URI.create(url.trim());
        String userInfo = uri.getUserInfo();
        if (!"cloudinary".equals(uri.getScheme()) || uri.getHost() == null || userInfo == null
                || !userInfo.contains(":")) {
            throw new IllegalStateException(
                    "CLOUDINARY_URL must look like cloudinary://<api_key>:<api_secret>@<cloud_name>");
        }
        String[] keyAndSecret = userInfo.split(":", 2);
        return Optional.of(new Credentials(uri.getHost(), keyAndSecret[0], keyAndSecret[1]));
    }

    public record Credentials(String cloudName, String apiKey, String apiSecret) {
    }
}
