package vn.rmit.roomscanner.cp.identity.domain;

public class DuplicateIdentifierException extends RuntimeException {
    private final String field;

    public DuplicateIdentifierException(String field) {
        super("Duplicate " + field);
        this.field = field;
    }

    public String field() {
        return field;
    }
}
