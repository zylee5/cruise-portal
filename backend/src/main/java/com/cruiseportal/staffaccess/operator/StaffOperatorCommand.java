package com.cruiseportal.staffaccess.operator;

import com.cruiseportal.staffaccess.account.StaffIdentityProtection.IdentityInput;
import com.cruiseportal.staffaccess.operator.StaffOperatorService.BootstrapResult;
import com.cruiseportal.staffaccess.operator.StaffOperatorService.OperatorFailure;
import com.cruiseportal.staffaccess.operator.StaffOperatorService.PasswordResetResult;
import com.cruiseportal.staffaccess.operator.StaffOperatorService.PermissionChangeResult;
import com.cruiseportal.staffaccess.operator.StaffOperatorService.StatusChangeResult;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Command parser, interactive prompt handler, and output formatter for the staff operator CLI (OPS-01).
 * Public within the staffaccess module so StaffOperatorCli can invoke it.
 */
@Component
public class StaffOperatorCommand {
    private final StaffOperatorService service;

    StaffOperatorCommand(StaffOperatorService service) {
        this.service = service;
    }

    public int run(String[] args, BufferedReader in, PrintStream out, PrintStream err) {
        if (args == null || args.length == 0 || "help".equals(args[0]) || "--help".equals(args[0]) || "-h".equals(args[0])) {
            printUsage(out);
            return args != null && args.length > 0 ? 0 : 1;
        }
        try {
            return switch (args[0]) {
                case "bootstrap-admin" -> runBootstrap(args, in, out, err);
                case "grant-admin" -> runGrant(args, out, err);
                case "revoke-admin" -> runRevoke(args, out, err);
                case "reset-password" -> runResetPassword(args, out, err);
                case "disable" -> runDisable(args, out, err);
                case "reactivate" -> runReactivate(args, out, err);
                default -> {
                    err.println("Unknown command: " + args[0]);
                    printUsage(err);
                    yield 1;
                }
            };
        } catch (OperatorFailure failure) {
            err.println("ERROR: " + failure.getMessage());
            return 1;
        } catch (Exception failure) {
            err.println("ERROR: Operator command failed. No changes were committed. Check the database, migrations, and key files.");
            return 1;
        }
    }

    private int runBootstrap(String[] args, BufferedReader in, PrintStream out, PrintStream err) throws IOException {
        if (args.length != 1) {
            err.println("Usage: bootstrap-admin (identity details are entered interactively, not as arguments)");
            return 1;
        }
        String fullName = prompt(in, out, "Full name: ");
        String dateOfBirth = prompt(in, out, "Date of birth (YYYY-MM-DD): ");
        String documentType = prompt(in, out, "Document type (PASSPORT or NATIONAL_ID): ").toUpperCase(Locale.ROOT);
        String issuingCountry = prompt(in, out, "Issuing country (2-letter ISO code, e.g. MY): ").toUpperCase(Locale.ROOT);
        String documentNumber = prompt(in, out, "Document number: ");
        String expirationRaw = prompt(in, out, "Expiration date (YYYY-MM-DD, leave blank for non-expiring NATIONAL_ID): ");
        String expirationDate = expirationRaw.isEmpty() ? null : expirationRaw;

        BootstrapResult result = service.bootstrapAdmin(new IdentityInput(
                fullName, dateOfBirth, documentType, issuingCountry, documentNumber,
                expirationDate, !expirationRaw.isEmpty()));
        out.println("Created administrator account: " + result.staffId());
        out.println("State: PENDING_ACTIVATION");
        out.println("Administrative permissions: " + String.join(", ", result.permissions()));
        out.println("Temporary password (shown one time, expires " + result.expiresAt() + "): "
                + result.temporaryPassword());
        if (result.warnings().contains("PASSPORT_EXPIRING")) {
            out.println("Warning: passport expires within three months or is already expired.");
        }
        return 0;
    }

    private int runGrant(String[] args, PrintStream out, PrintStream err) {
        if (args.length < 3) {
            err.println("Usage: grant-admin <STAFF_ID> <PERMISSION...>");
            err.println("Valid permissions: " + String.join(", ", StaffOperatorService.ALLOWED_PERMISSIONS));
            return 1;
        }
        List<String> permissions = Arrays.asList(args).subList(2, args.length);
        PermissionChangeResult result = service.grantAdmin(args[1], permissions);
        out.println("Updated administrative permissions for " + result.staffId() + ".");
        if (!result.changed().isEmpty()) {
            out.println("Granted: " + String.join(", ", result.changed()));
        }
        if (!result.unchanged().isEmpty()) {
            out.println("Already held: " + String.join(", ", result.unchanged()));
        }
        return 0;
    }

    private int runRevoke(String[] args, PrintStream out, PrintStream err) {
        if (args.length < 3) {
            err.println("Usage: revoke-admin <STAFF_ID> <PERMISSION...>");
            err.println("Valid permissions: " + String.join(", ", StaffOperatorService.ALLOWED_PERMISSIONS));
            return 1;
        }
        List<String> permissions = Arrays.asList(args).subList(2, args.length);
        PermissionChangeResult result = service.revokeAdmin(args[1], permissions);
        out.println("Updated administrative permissions for " + result.staffId() + ".");
        if (!result.changed().isEmpty()) {
            out.println("Revoked: " + String.join(", ", result.changed()));
        }
        if (!result.unchanged().isEmpty()) {
            out.println("Not held: " + String.join(", ", result.unchanged()));
        }
        return 0;
    }

    private int runResetPassword(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 2) {
            err.println("Usage: reset-password <STAFF_ID>");
            return 1;
        }
        PasswordResetResult result = service.resetPassword(args[1]);
        out.println("Reset password for " + result.staffId() + " (state preserved: " + result.state() + ").");
        out.println("Temporary password (shown one time, expires " + result.expiresAt() + "): "
                + result.temporaryPassword());
        return 0;
    }

    private int runDisable(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 3) {
            err.println("Usage: disable <STAFF_ID> <REASON>");
            return 1;
        }
        StatusChangeResult result = service.disable(args[1], args[2]);
        out.println("Disabled staff account " + result.staffId() + " (state: " + result.toState()
                + "). All active sessions ended.");
        return 0;
    }

    private int runReactivate(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 2) {
            err.println("Usage: reactivate <STAFF_ID>");
            return 1;
        }
        StatusChangeResult result = service.reactivate(args[1]);
        out.println("Reactivated staff account " + result.staffId() + " (state restored: " + result.toState() + ").");
        return 0;
    }

    private static String prompt(BufferedReader in, PrintStream out, String label) throws IOException {
        out.print(label);
        out.flush();
        String line = in.readLine();
        if (line == null) {
            throw new OperatorFailure("Input ended before all required identity fields were provided.");
        }
        return line.trim();
    }

    public static int printUsage(PrintStream target, boolean helpRequested) {
        target.println("Staff operator CLI commands:");
        target.println("  bootstrap-admin                         Create the first administrator interactively");
        target.println("  grant-admin <STAFF_ID> <PERMISSION...>  Grant administrative permission(s)");
        target.println("  revoke-admin <STAFF_ID> <PERMISSION...> Revoke administrative permission(s)");
        target.println("  reset-password <STAFF_ID>               Issue a one-time 24-hour temporary password");
        target.println("  disable <STAFF_ID> <REASON>             Disable an active or pending staff account");
        target.println("  reactivate <STAFF_ID>                   Reactivate a disabled staff account");
        target.println();
        target.println("Valid administrative permissions:");
        for (String permission : StaffOperatorService.ALLOWED_PERMISSIONS) {
            target.println("  - " + permission);
        }
        return helpRequested ? 0 : 1;
    }

    private static void printUsage(PrintStream target) {
        printUsage(target, true);
    }
}
