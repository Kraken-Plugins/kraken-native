package com.kraken.api;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientBuildTest {

    /** A fake exe: padding, then a VS_FIXEDFILEINFO header for version major.minor.build.private. */
    private static byte[] exeWithVersion(int major, int minor, int build, int priv) {
        ByteBuffer buf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN);
        buf.position(101); // deliberately unaligned
        buf.putInt(0xFEEF04BD).putInt(0x00010000).putInt(major << 16 | minor).putInt(build << 16 | priv);
        return buf.array();
    }

    @Test
    void readsMajorMinorFromTheVersionResource() {
        ClientBuild build = ClientBuild.of(exeWithVersion(241, 3, 0, 0));
        assertEquals("241.3", build.version());
        assertEquals(64, build.sha256().length());
    }

    @Test
    void ignoresBuildAndPrivateParts() {
        assertEquals("241.3", ClientBuild.version(exeWithVersion(241, 3, 7, 1)));
    }

    @Test
    void rejectsAnExeWithoutAVersionResource() {
        assertThrows(IllegalArgumentException.class, () -> ClientBuild.version(new byte[512]));
    }

    @Test
    void ordersVersionsByNumber() {
        List<String> versions = new ArrayList<>(List.of("243.10", "243.2", "242.11"));
        versions.sort(ClientBuild.VERSION_ORDER);
        assertEquals(List.of("242.11", "243.2", "243.10"), versions);
    }

    @Test
    void acceptsOnlyMajorDotMinor() {
        assertTrue(ClientBuild.isVersion("243.2"));
        assertFalse(ClientBuild.isVersion("243"));
        assertFalse(ClientBuild.isVersion("243.2.1"));
        assertFalse(ClientBuild.isVersion("243.2-old"));
    }
}
