package com.cruiseportal.dining;

interface MenuScanner {
    /** Returns null for a clean stream, or a contract failure reason. */
    String scan(byte[] content);
}
