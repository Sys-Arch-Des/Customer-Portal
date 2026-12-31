package vn.rmit.roomscanner.cp.payment.config;

import java.nio.file.Path;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.payment.service.ProviderAccountImporter;

/**
 * Loads {@code cp.payment.provider-accounts.import-file} on start (operator hand-over, contract §8.8). With
 * {@code import-only=true} the process exits after the import, so the operator can run it once next to the
 * deployed service:
 *
 * <pre>{@code
 * docker compose run --rm -v ./accounts.json:/run/import/accounts.json:ro \
 *   -e CP_PAYMENT_PROVIDER_ACCOUNTS_IMPORT_FILE=/run/import/accounts.json \
 *   -e CP_PAYMENT_PROVIDER_ACCOUNTS_IMPORT_ONLY=true payment-service
 * }</pre>
 *
 * A file that cannot be loaded stops the start, so a broken hand-over is never half applied silently.
 */
@Component
@ConditionalOnExpression("'${cp.payment.provider-accounts.import-file:}' != ''")
public class ProviderAccountImportRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(ProviderAccountImportRunner.class);

    private final ProviderAccountImporter importer;
    private final ProviderAccountProperties properties;
    private final ConfigurableApplicationContext context;

    public ProviderAccountImportRunner(ProviderAccountImporter importer, ProviderAccountProperties properties,
                                       ConfigurableApplicationContext context) {
        this.importer = importer;
        this.properties = properties;
        this.context = context;
    }

    @Override
    public void run(ApplicationArguments args) {
        var lines = importer.importFile(Path.of(properties.importFile()));
        log.info("Loaded {} provider account(s) from {}", lines.size(), Path.of(properties.importFile()).getFileName());
        if (properties.importOnly()) {
            log.info("Provider account import finished; exiting (import-only)");
            System.exit(SpringApplication.exit(context, () -> 0));
        }
    }
}
