package org.fe57.atomspectra;

public class CancellationToken {
    private volatile boolean isCancelled = false;

    public void cancel() {
        isCancelled = true;
    }

    public void check() throws java.io.InterruptedIOException {
        if (isCancelled) throw new java.io.InterruptedIOException("Cancelled");
    }

    public boolean isCancelled() {
        return isCancelled;
    }

}
