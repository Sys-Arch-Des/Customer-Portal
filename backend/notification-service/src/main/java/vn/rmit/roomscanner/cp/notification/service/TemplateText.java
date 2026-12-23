package vn.rmit.roomscanner.cp.notification.service;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

//Fills {@code {{name}}} placeholders. A value is inserted as plain text and never expanded again. 
final class TemplateText {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{(\\w+)}}");

    private TemplateText() {
    }

    static String render(String template, Map<String, String> values) {
        return PLACEHOLDER.matcher(template)
                .replaceAll(match -> Matcher.quoteReplacement(values.getOrDefault(match.group(1), "")));
    }
}
