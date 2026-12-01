package com.cruiseportal.staffaccess.api;

import com.cruiseportal.staffaccess.account.StaffIdentityProtection;
import com.cruiseportal.staffaccess.operator.StaffOperatorCommand;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Import;

/**
 * Public entry point for the production staff operator CLI (OPS-01).
 * Starts a minimal non-web Spring context with Flyway and schedulers disabled, executes one command, and closes cleanly.
 */
public final class StaffOperatorCli {
    private StaffOperatorCli() {}

    @EnableAutoConfiguration
    @Import(StaffIdentityProtection.class)
    @ComponentScan(basePackages = {"com.cruiseportal.audit", "com.cruiseportal.staffaccess.operator"})
    private static final class CliContext {}

    public static int execute(String[] args) {
        return execute(args, System.in, System.out, System.err);
    }

    public static int execute(String[] args, InputStream in, PrintStream out, PrintStream err) {
        return execute(args, in, out, err, Map.of());
    }

    static int execute(String[] args, InputStream in, PrintStream out, PrintStream err, Map<String, Object> extraProperties) {
        if (args == null || args.length == 0 || "help".equals(args[0]) || "--help".equals(args[0]) || "-h".equals(args[0])) {
            return StaffOperatorCommand.printUsage(out, args != null && args.length > 0);
        }
        var properties = new LinkedHashMap<String, Object>();
        properties.put("spring.flyway.enabled", false);
        properties.put("spring.task.scheduling.enabled", false);
        properties.put("spring.main.lazy-initialization", true);
        properties.put("logging.level.root", "OFF");
        properties.putAll(extraProperties);
        var runArgs = extraProperties.entrySet().stream()
                .map(entry -> "--" + entry.getKey() + "=" + entry.getValue())
                .toArray(String[]::new);
        try (var context = new SpringApplicationBuilder(CliContext.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .properties(properties)
                .run(runArgs)) {
            var command = context.getBean(StaffOperatorCommand.class);
            var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            return command.run(args, reader, out, err);
        } catch (Exception failure) {
            err.println("ERROR: Could not start staff operator CLI. Check the database connection and staff identity key files.");
            return 1;
        }
    }
}
