package com.cruiseportal;

import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class CruisePortalApplication {
    public static void main(String[] args) {
        if (args.length > 0 && "cli".equals(args[0])) {
            System.exit(runOperatorCli(Arrays.copyOfRange(args, 1, args.length)));
        }
        SpringApplication.run(CruisePortalApplication.class, args);
    }

    private static int runOperatorCli(String[] cliArgs) {
        try {
            Class<?> cli = Class.forName("com.cruiseportal.staffaccess.api.StaffOperatorCli");
            return (Integer) cli.getMethod("execute", String[].class).invoke(null, (Object) cliArgs);
        } catch (Exception failure) {
            System.err.println("ERROR: Could not start staff operator CLI.");
            return 1;
        }
    }
}
