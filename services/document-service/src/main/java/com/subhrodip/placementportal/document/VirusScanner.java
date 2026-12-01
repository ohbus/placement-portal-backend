package com.subhrodip.placementportal.document;

public interface VirusScanner {
    ScanResult scan(byte[] content);
}
