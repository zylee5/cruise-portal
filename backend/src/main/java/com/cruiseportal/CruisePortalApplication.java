package com.cruiseportal;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class CruisePortalApplication {
    @org.springframework.context.annotation.Bean
    java.util.concurrent.Semaphore loginSlots() {
        // Each password or PIN verification uses 64 MiB. Both portals share this limit.
        return new java.util.concurrent.Semaphore(2);
    }

    public static void main(String[] args) {
        SpringApplication.run(CruisePortalApplication.class, args);
    }
}
