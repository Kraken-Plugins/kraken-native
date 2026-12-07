package com.kraken.client.callback;

import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinNT;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link HookPort} and {@link NativeEventServer#listen}: each Kraken listens on a port of its own and publishes it
 * where the hook in its game looks, by that game's process id. The mapping is read back the way the DLL reads it.
 *
 * <p>Windows process ids are multiples of four, so the odd ids used here can't belong to a running game, and a Kraken
 * running beside the tests keeps its own mapping.
 */
@EnabledOnOs(OS.WINDOWS)
class HookPortTest {

    private static final long GAME = ProcessHandle.current().pid() + 1;
    private static final long OTHER_GAME = GAME + 2;

    @Test
    void theHookFindsThePortByItsGamesProcessId() {
        try (HookPort ignored = HookPort.publish(GAME, 50123)) {
            assertEquals(50123, readPort(GAME));
        }
    }

    @Test
    void twoGamesEachFindTheirOwnPort() {
        try (HookPort ignored = HookPort.publish(GAME, 50123);
             HookPort alsoIgnored = HookPort.publish(OTHER_GAME, 50124)) {
            assertEquals(50123, readPort(GAME));
            assertEquals(50124, readPort(OTHER_GAME));
        }
    }

    @Test
    void aPortSomeoneElsePublishedForTheGameIsRefused() {
        try (HookPort ignored = HookPort.publish(GAME, 50123)) {
            IllegalStateException failure = assertThrows(IllegalStateException.class,
                    () -> HookPort.publish(GAME, 50124));
            assertTrue(failure.getMessage().contains("already exists"), failure.getMessage());
            assertEquals(50123, readPort(GAME), "the first port stays published");
        }
    }

    @Test
    void aClosedPortIsGone() {
        HookPort port = HookPort.publish(GAME, 50123);
        port.close();
        port.close();

        assertNull(Kernel32.INSTANCE.OpenFileMapping(WinNT.SECTION_MAP_READ, false,
                NativeProtocol.portMappingName(GAME)));
    }

    @Test
    void twoKrakensEachTakeTheirOwnGamesConnection() throws IOException {
        try (ServerSocket first = NativeEventServer.listen();
             ServerSocket second = NativeEventServer.listen();
             HookPort ignored = HookPort.publish(GAME, first.getLocalPort());
             HookPort alsoIgnored = HookPort.publish(OTHER_GAME, second.getLocalPort())) {
            assertEquals(1, roundTrip(GAME, first, 1));
            assertEquals(2, roundTrip(OTHER_GAME, second, 2));
        }
    }

    /**
     * Connects as the hook in one game would, on the port published for it, and has the server it reaches send a byte.
     *
     * @param pid    the game's process id
     * @param server the server that should take the connection
     * @param marker the byte the server sends
     * @return the byte the hook read
     * @throws IOException if the connection fails
     */
    private static int roundTrip(long pid, ServerSocket server, int marker) throws IOException {
        try (Socket hook = new Socket(InetAddress.getLoopbackAddress(), readPort(pid));
             Socket accepted = server.accept();
             OutputStream out = accepted.getOutputStream();
             InputStream in = hook.getInputStream()) {
            out.write(marker);
            out.flush();
            return in.read();
        }
    }

    /**
     * Reads a game's published port as the DLL does: opens the mapping by name and checks the magic.
     *
     * @param pid the game's process id
     * @return the port
     */
    private static int readPort(long pid) {
        WinNT.HANDLE handle = Kernel32.INSTANCE.OpenFileMapping(WinNT.SECTION_MAP_READ, false,
                NativeProtocol.portMappingName(pid));
        assertNotNull(handle, "no port published for pid " + pid);
        try {
            Pointer view = Kernel32.INSTANCE.MapViewOfFile(handle, WinNT.SECTION_MAP_READ, 0, 0,
                    NativeProtocol.PORT_BLOCK_SIZE);
            assertNotNull(view, "the port mapping can't be read");
            try {
                ByteBuffer block = ByteBuffer.wrap(view.getByteArray(0, NativeProtocol.PORT_BLOCK_SIZE))
                        .order(ByteOrder.LITTLE_ENDIAN);
                assertEquals(NativeProtocol.PORT_MAGIC, block.getInt());
                return block.getInt();
            } finally {
                Kernel32.INSTANCE.UnmapViewOfFile(view);
            }
        } finally {
            Kernel32.INSTANCE.CloseHandle(handle);
        }
    }
}
