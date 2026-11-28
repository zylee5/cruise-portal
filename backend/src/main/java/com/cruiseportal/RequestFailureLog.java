package com.cruiseportal;

import java.sql.SQLException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Write one sanitized line for each unexpected failure that both portals return as 503. */
public final class RequestFailureLog {
    private static final Logger LOG = LoggerFactory.getLogger(RequestFailureLog.class);

    private RequestFailureLog() {
    }

    /**
     * Log the request ID, the route template, the exception classes and the SQLState only.
     * Exception messages, stack traces, parameters, bodies and cookies can hold credentials or personal data, so they stay out.
     */
    public static void unavailable(UUID requestId, String routeTemplate, Throwable failure) {
        Throwable root = failure;
        String sqlState = null;
        for (Throwable cause = failure; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            root = cause;
            if (sqlState == null && cause instanceof SQLException sql) {
                sqlState = sql.getSQLState();
            }
        }
        LOG.error("Request failed requestId={} route={} exception={} rootCause={} sqlState={}", requestId,
                routeTemplate == null ? "unmatched" : routeTemplate, failure.getClass().getName(), root.getClass().getName(),
                sqlState == null ? "none" : sqlState);
    }
}
