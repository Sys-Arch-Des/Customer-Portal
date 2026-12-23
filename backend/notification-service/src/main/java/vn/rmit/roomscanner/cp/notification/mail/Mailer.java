package vn.rmit.roomscanner.cp.notification.mail;

public interface Mailer {
    // Returns when the provider has accepted the email. Throws {@link MailFailure} otherwise. */
    void send(OutgoingEmail email);
}