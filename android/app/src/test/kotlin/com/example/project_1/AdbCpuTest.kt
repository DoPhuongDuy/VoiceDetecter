package com.example.project_1

import com.example.project_1.monitoring.AdbCpu
import org.junit.Assert.*
import org.junit.Test

class AdbCpuTest {
    @Test fun acceptsFreshReadingIncludingZero() {
        assertEquals(42.57, AdbCpu.parse("100.10 4257\n", 101000)!!, 0.001)
        assertEquals(0.0, AdbCpu.parse("100.10 0", 101000)!!, 0.0)
    }

    @Test fun ignoresStaleFutureAndIncompleteSamples() {
        for (sample in listOf("10 30", "120 30", "100 10001", "100 -1", "NaN 40", "100 ", "")) {
            assertNull(AdbCpu.parse(sample, 101000))
        }
    }
}
