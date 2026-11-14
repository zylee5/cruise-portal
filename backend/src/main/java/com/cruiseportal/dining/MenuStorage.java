package com.cruiseportal.dining;

interface MenuStorage {
    void put(String key, byte[] content);
    byte[] get(String key);
    void delete(String key);
}
