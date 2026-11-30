package com.cruiseportal.dining.menu.file;

public interface MenuStorage {
    void put(String key, byte[] content);
    byte[] get(String key);
    void delete(String key);
}
