package com.cruiseportal.staffaccess;

/**
 * Domain rejection within the Staff & Access module, mapped to the shared {@code ApiError} body by
 * {@link StaffExceptionHandler} (TDD §2.2). Public within the staffaccess module only.
 */
public final class StaffProblem extends RuntimeException {
    private final int status;
    private final String code;
    private final String fieldName;

    private StaffProblem(int status, String code, String fieldName) {
        super(message(code));
        this.status = status;
        this.code = code;
        this.fieldName = fieldName;
    }

    public static StaffProblem of(int status, String code) {
        return new StaffProblem(status, code, null);
    }

    public static StaffProblem invalidRequest() {
        return new StaffProblem(400, "INVALID_REQUEST", null);
    }

    public static StaffProblem invalidField(String field) {
        return new StaffProblem(400, "INVALID_REQUEST", field);
    }

    public static void require(boolean valid, int status, String code) {
        if (!valid) {
            throw of(status, code);
        }
    }

    public static void requireField(boolean valid, String field) {
        if (!valid) {
            throw invalidField(field);
        }
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public String fieldName() {
        return fieldName;
    }

    public static String message(String code) {
        return switch (code) {
            case "INVALID_REQUEST" -> "Some details aren't valid. Check the highlighted fields.";
            case "INVALID_CREDENTIALS" -> "Sign-in failed. Check your Staff ID and password.";
            case "AUTHENTICATION_REQUIRED" -> "Sign in to continue.";
            case "ACCESS_DENIED" -> "You do not have access to this operation.";
            case "DEMO_ACCOUNT_PROTECTED" -> "This account is part of the public demo, so this change is blocked. Use a practice account instead.";
            case "CSRF_INVALID" -> "Refresh this page and try again.";
            case "ALREADY_AUTHENTICATED" -> "You are already signed in.";
            case "FILE_TOO_LARGE" -> "Use a file of 5 MB or less.";
            case "REQUEST_TOO_LARGE" -> "The request is too large.";
            case "LOGIN_RESTRICTED" -> "Sign-in is temporarily restricted. Try again later.";
            case "ROLE_NOT_FOUND" -> "The role no longer exists.";
            case "VENUE_NOT_FOUND" -> "The venue could not be found.";
            case "ROLE_NAME_TAKEN" -> "Choose a name that is unique for this venue type.";
            case "ROLE_IN_USE" -> "Remove the role's venue assignments before you delete it.";
            case "PREVIEW_STALE" -> "Review the latest impact before you confirm the change.";
            case "ACCOUNT_NOT_ASSIGNABLE" -> "You cannot change assignments for an archived account.";
            case "ACCOUNT_NOT_FOUND" -> "The staff account was not found.";
            case "REVISION_CONFLICT" -> "Someone else changed this account. Reload the page to see the latest details.";
            case "DUPLICATE_IDENTITY" -> "This document matches an existing staff identity.";
            case "DUPLICATE_REVIEW_REQUIRED" -> "Verify that this is a different person and provide a justification.";
            case "INVALID_STATE_TRANSITION" -> "This account status change is not permitted.";
            case "REQUEST_ID_REUSED" -> "This change was already submitted. Reload the account and try again.";
            case "PASSWORD_CHANGE_REQUIRED" -> "Change your temporary password to continue.";
            case "LAST_ACCOUNT_ADMINISTRATOR" -> "Keep at least one active account administrator.";
            case "NOT_FOUND" -> "The requested resource does not exist.";
            default -> "The service is unavailable. Try again later.";
        };
    }
}
