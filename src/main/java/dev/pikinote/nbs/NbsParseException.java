package dev.pikinote.nbs;

/**
 * Checked exception thrown when an {@code .nbs} file is malformed, truncated, or uses an unsupported format version.
 */
public final class NbsParseException extends Exception {

    private static final long serialVersionUID = 1L;

    public NbsParseException(String message) {
        super(message);
    }

    public NbsParseException(String message, Throwable cause) {
        super(message, cause);
    }
}
