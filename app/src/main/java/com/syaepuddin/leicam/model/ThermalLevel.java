package com.syaepuddin.leicam.model;

public enum ThermalLevel {
    NORMAL("THERM OK"),
    MODERATE("THERM MOD"),
    SEVERE("THERM SEV"),
    CRITICAL("THERM CRIT");

    private final String shortLabel;

    ThermalLevel(String shortLabel) {
        this.shortLabel = shortLabel;
    }

    public String getShortLabel() {
        return shortLabel;
    }
}
