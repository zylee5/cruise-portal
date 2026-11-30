package com.cruiseportal;

import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Coordinates two-phase external object-storage transfers with the staff portal filter so storage I/O
 * runs outside the shared staff advisory lock and request transaction (F-06 §4, D-01-D-02).
 */
public sealed interface DeferredTransfer {
    String ATTRIBUTE = DeferredTransfer.class.getName();

    record Result(int status, Object body, Map<String, String> headers) {
        public Result(int status, Object body) {
            this(status, body, Map.of());
        }
    }

    record UploadInput(String mutationId, byte[] content, String filename) {}

    record StagedUpload(String mutationId, byte[] content, String filename, String stagedKey) {}

    record Upload(Function<UploadInput, String> stage, Function<StagedUpload, Result> complete)
            implements DeferredTransfer {}

    record Download(Supplier<byte[]> fetch, Function<byte[], Result> complete)
            implements DeferredTransfer {}
}
