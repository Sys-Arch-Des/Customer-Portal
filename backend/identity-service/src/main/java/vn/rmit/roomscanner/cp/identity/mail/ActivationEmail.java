package vn.rmit.roomscanner.cp.identity.mail;

import org.springframework.web.util.HtmlUtils;

final class ActivationEmail {
    static final String SUBJECT = "Activate your RoomScanner account";

    private ActivationEmail() {
    }

    static String text(String link) {
        return "Open this link within 24 hours to activate your account: " + link;
    }

    static String html(String link) {
        return "<p>Welcome to RoomScanner.</p><p><a href=\"" + HtmlUtils.htmlEscape(link)
                + "\">Activate your account</a>. The link is valid for 24 hours.</p>";
    }
}
