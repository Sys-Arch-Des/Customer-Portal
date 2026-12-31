package vn.rmit.roomscanner.cp.payment.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository.Account;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository.Key;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository.Purpose;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository.Status;

/**
 * Loads Team 13's provider account hand-over file (contract §8.8, M2-40):
 *
 * <pre>{@code
 * { "platformCode": "platform-14",
 *   "accounts": [
 *     { "providerId": "p-1", "gateway": "PAYPAL", "purpose": "RETURN_SOURCE",
 *       "data": { "clientId": "…", "clientSecret": "…" } },
 *     { "providerId": "p-1", "gateway": "PAYPAL", "purpose": "RELEASE_PAYEE", "status": "ACTIVE",
 *       "data": { "receiver": "provider@example.com", "receiverType": "EMAIL" } } ] }
 * }</pre>
 *
 * The whole file is checked first and refused as a whole if one entry is wrong. Each entry is an upsert keyed by
 * {@code (platformCode, providerId, gateway, purpose)}, so loading the same file twice changes nothing. A
 * {@code RETURN_SOURCE} secret goes to {@link ProviderSecrets}; {@code payment_db} keeps the file name and the last
 * four characters of the client ID. {@code status: DISABLED} keeps the row and its references. The reply for
 * Team 13 lists the keys and masked references only.
 */
@Service
public class ProviderAccountImporter {

    private static final Logger log = LoggerFactory.getLogger(ProviderAccountImporter.class);
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9._:-]{1,100}");
    private static final Pattern PLATFORM = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private final ProviderAccountRepository accounts;
    private final ProviderSecrets secrets;
    private final TransactionTemplate transaction;
    private final ObjectMapper json;

    public ProviderAccountImporter(ProviderAccountRepository accounts, ProviderSecrets secrets,
                                   TransactionTemplate transaction, ObjectMapper json) {
        this.accounts = accounts;
        this.secrets = secrets;
        this.transaction = transaction;
        this.json = json;
    }

    /** One checked entry. The secret is held only until it is written to the secret store. */
    private record Entry(Key key, Status status, String clientId, String clientSecret, String receiver,
                         String receiverType, boolean hasData) {
        @Override
        public String toString() {
            return "Entry[" + key + ", " + status + "]";
        }
    }

    /** Thrown for a file that cannot be loaded; the message never contains a secret. */
    public static final class InvalidFile extends RuntimeException {
        public InvalidFile(String message) {
            super(message);
        }
    }

    /** Loads the file and returns one masked line per account, e.g. {@code platform-14/p-1/PAYPAL/RETURN_SOURCE ACTIVE ****ab12}. */
    public List<String> importFile(Path file) {
        JsonNode root;
        try {
            root = json.readTree(Files.readString(file));
        } catch (IOException unreadable) {
            // Jackson's message may quote the file content, so only the type is reported.
            throw new InvalidFile("Cannot read the provider account file " + file.getFileName() + " ("
                    + unreadable.getClass().getSimpleName() + ")");
        }
        List<Entry> entries = parse(root);
        if (entries.stream().anyMatch(e -> e.key().purpose() == Purpose.RETURN_SOURCE && e.clientSecret() != null)
                && !secrets.configured()) {
            throw new InvalidFile("Set PROVIDER_ACCOUNT_SECRETS_DIR before loading RETURN_SOURCE accounts");
        }
        List<Account> rows = new ArrayList<>();
        List<Key> disableOnly = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.status() == Status.DISABLED && !entry.hasData()) {
                disableOnly.add(entry.key());
                continue;
            }
            if (entry.key().purpose() == Purpose.RETURN_SOURCE) {
                String ref = entry.clientSecret() == null ? null
                        : secrets.write(entry.key(), entry.clientId(), entry.clientSecret());
                rows.add(new Account(entry.key(), entry.status(), null, null, ref, last4(entry.clientId())));
            } else {
                rows.add(new Account(entry.key(), entry.status(), entry.receiver(), entry.receiverType(), null,
                        last4(entry.receiver())));
            }
        }
        List<String> lines = new ArrayList<>();
        transaction.executeWithoutResult(status -> {
            rows.forEach(accounts::upsert);
            for (Key key : disableOnly) {
                if (!accounts.disable(key)) {
                    accounts.upsert(new Account(key, Status.DISABLED, null, null, null, null));
                }
            }
        });
        for (Entry entry : entries) {
            Account stored = accounts.find(entry.key()).orElseThrow();
            String line = stored.key() + " " + stored.status() + " ****"
                    + (stored.maskedReference() == null ? "" : stored.maskedReference());
            lines.add(line);
            log.info("Provider account loaded: {}", line);
        }
        return lines;
    }

    private List<Entry> parse(JsonNode root) {
        String platform = text(root, "platformCode");
        if (platform == null || !PLATFORM.matcher(platform).matches()) {
            throw new InvalidFile("platformCode is missing or invalid");
        }
        JsonNode list = root.path("accounts");
        if (!list.isArray() || list.isEmpty()) {
            throw new InvalidFile("accounts must be a non-empty array");
        }
        List<Entry> entries = new ArrayList<>();
        Set<Key> seen = new HashSet<>();
        for (int i = 0; i < list.size(); i++) {
            JsonNode item = list.get(i);
            String where = "accounts[" + i + "]";
            String provider = text(item, "providerId");
            if (provider == null || !ID.matcher(provider).matches()) {
                throw new InvalidFile(where + ".providerId is missing or invalid");
            }
            if (!"PAYPAL".equals(text(item, "gateway"))) {
                throw new InvalidFile(where + ".gateway must be PAYPAL");
            }
            Purpose purpose;
            try {
                purpose = Purpose.valueOf(String.valueOf(text(item, "purpose")));
            } catch (IllegalArgumentException wrong) {
                throw new InvalidFile(where + ".purpose must be RETURN_SOURCE or RELEASE_PAYEE");
            }
            Status status;
            try {
                status = text(item, "status") == null ? Status.ACTIVE : Status.valueOf(text(item, "status"));
            } catch (IllegalArgumentException wrong) {
                throw new InvalidFile(where + ".status must be ACTIVE or DISABLED");
            }
            Key key = new Key(platform, provider, "PAYPAL", purpose);
            if (!seen.add(key)) {
                throw new InvalidFile(where + " repeats " + key);
            }
            JsonNode data = item.path("data");
            boolean hasData = data.isObject() && !data.isEmpty();
            if (!hasData && status == Status.ACTIVE) {
                throw new InvalidFile(where + ".data is required for an ACTIVE account");
            }
            if (!hasData) {
                entries.add(new Entry(key, status, null, null, null, null, false));
            } else if (purpose == Purpose.RETURN_SOURCE) {
                String clientId = text(data, "clientId");
                String clientSecret = text(data, "clientSecret");
                if (clientId == null || clientId.length() < 4 || clientId.length() > 200
                        || clientSecret == null || clientSecret.length() < 4 || clientSecret.length() > 500) {
                    throw new InvalidFile(where + ".data needs clientId and clientSecret");
                }
                entries.add(new Entry(key, status, clientId, clientSecret, null, null, true));
            } else {
                String receiver = text(data, "receiver");
                String type = text(data, "receiverType");
                if (receiver == null || receiver.length() < 4 || receiver.length() > 254
                        || !("EMAIL".equals(type) || "PAYPAL_ID".equals(type))
                        || ("EMAIL".equals(type) && !receiver.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))
                        || ("PAYPAL_ID".equals(type) && !receiver.matches("[A-Z0-9]{8,20}"))) {
                    throw new InvalidFile(where + ".data needs a receiver and receiverType EMAIL or PAYPAL_ID");
                }
                entries.add(new Entry(key, status, null, null, receiver, type, true));
            }
        }
        return entries;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isTextual()) {
            return null;
        }
        String text = value.asText().strip();
        return text.isEmpty() ? null : text;
    }

    static String last4(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 4 ? value : value.substring(value.length() - 4);
    }
}
