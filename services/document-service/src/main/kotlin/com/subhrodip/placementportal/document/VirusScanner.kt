package com.subhrodip.placementportal.document

interface VirusScanner {
    fun scan(content: ByteArray): ScanResult
}
