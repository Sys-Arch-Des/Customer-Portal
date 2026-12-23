package vn.rmit.roomscanner.cp.notification.mail;

// The provider did not accept an email. The message never contains the recipient or the content.
public class MailFailure extends RuntimeException {

    private final boolean temporary;

    public MailFailure(String reason, boolean temporary) {
        super(reason);
        this.temporary = temporary;
    }

    // False when sending the same email again cannot succeed.
    public boolean temporary() {
        return temporary;
    }
}