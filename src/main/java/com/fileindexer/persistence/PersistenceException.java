package com.fileindexer.persistence;

/** Unchecked wrapper for storage failures, so callers are not forced to handle SQLException. */
public final class PersistenceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    public PersistenceException(String message, Throwable cause) {
        super(message, cause);
    }

    public PersistenceException(String message) {
        super(message);
    }
}
