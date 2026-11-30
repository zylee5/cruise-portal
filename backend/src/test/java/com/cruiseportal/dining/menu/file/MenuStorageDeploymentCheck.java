package com.cruiseportal.dining.menu.file;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

/** Deployment check in the fixtures image. Uses the same S3 client and profile as the backend. */
public final class MenuStorageDeploymentCheck {
    private MenuStorageDeploymentCheck() {}

    public static void main(String[] args) {
        String key = "deployment-check/" + UUID.randomUUID();
        byte[] content = "menu storage verification".getBytes(StandardCharsets.UTF_8);
        try (var storage = new S3MenuStorage("", args[0], "", "", args[1])) {
            try {
                storage.put(key, content);
                if (!Arrays.equals(storage.get(key), content)) {
                    throw new IllegalStateException("Menu storage returned different content.");
                }
            } finally {
                storage.delete(key);
            }
        }
    }
}
