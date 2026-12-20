package flashbackmcp;

/** A problem to be told to the caller as it is, without a stack trace. */
public final class ToolError extends RuntimeException {
    public ToolError(String message) {
        super(message);
    }
}
