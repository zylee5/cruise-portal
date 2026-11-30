package com.cruiseportal.dining.menu.file;

public interface MenuScanner {
    /** Returns null for a clean stream, or a contract failure reason. */
    String scan(byte[] content);

    /** Returns true when this scanner does not call ClamAV. A passed file then records SKIPPED instead of CLEAN. */
    default boolean skipsMalwareScan() {
        return false;
    }
}
