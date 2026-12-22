package vn.rmit.roomscanner.cp.notification.domain;

import java.util.Map;
import java.util.UUID;

/*A notification to store. {@code values} fill the template placeholders; {@code recipient} is the address for 
 *an email template and null for an in-app one.
 */
public record NewNotification(UUID customerId, TemplateCode template, SourceType sourceType, String sourceId,
                              Map<String, String> values, String recipient) {

    /** One notification per template and source object, however often the outcome is delivered (contract §8.14). */
    public String dedupKey() {
        return template + ":" + sourceId;
    }
}
