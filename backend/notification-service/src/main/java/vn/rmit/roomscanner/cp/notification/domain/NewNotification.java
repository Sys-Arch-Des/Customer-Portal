package vn.rmit.roomscanner.cp.notification.domain;

import java.util.Map;
import java.util.UUID;

import vn.rmit.roomscanner.cp.notification.dto.EventSuggestions;

// A notification to store. {@code values} fill the placeholders of the template. {@code details} is shown next to the
// text and is null for everything but stay suggestions.
public record NewNotification(UUID customerId, TemplateCode template, SourceType sourceType, String sourceId,
                              Map<String, String> values, EventSuggestions details) {

    public NewNotification(UUID customerId, TemplateCode template, SourceType sourceType, String sourceId,
                           Map<String, String> values) {
        this(customerId, template, sourceType, sourceId, values, null);
    }

    // One notification per template and source object, however often the outcome is delivered (contract §8.14).
    public String dedupKey() {
        return template + ":" + sourceId;
    }
}