package com.kraken.client.callback;

import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinError;
import com.sun.jna.platform.win32.WinNT;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The loopback port {@link NativeEventServer} listens on, published for the DLL in a page-file-backed file mapping
 * named for the game's process ({@link NativeProtocol#portMappingName}, holding {@link NativeProtocol#portBlock}). The
 * DLL opens it with its own process id before each connection, so every Kraken listens on a port of its own and each
 * game's hook finds the Kraken that injected it. The mapping lives, for the DLL's reconnects, until {@link #close}.
 */
final class HookPort implements AutoCloseable {

    private final WinNT.HANDLE handle;
    private final AtomicBoolean closed = new AtomicBoolean();

    private HookPort(WinNT.HANDLE handle) {
        this.handle = handle;
    }

    /**
     * Publishes a port for the DLL in one game to read.
     *
     * @param pid  the game's process id
     * @param port the loopback port the server listens on
     * @return the published mapping; close it when the server closes
     * @throws IllegalStateException    if the mapping can't be made or written, or another process already made one
     *                                  under the game's name
     * @throws IllegalArgumentException if the port isn't 1 to 65535
     */
    static HookPort publish(long pid, int port) {
        byte[] block = NativeProtocol.portBlock(port);
        String name = NativeProtocol.portMappingName(pid);
        WinNT.HANDLE handle = Kernel32.INSTANCE.CreateFileMapping(WinBase.INVALID_HANDLE_VALUE, null,
                WinNT.PAGE_READWRITE, 0, block.length, name);
        int created = Native.getLastError();
        if (handle == null) {
            throw new IllegalStateException("CreateFileMapping " + name + " failed: " + created);
        }
        if (created == WinError.ERROR_ALREADY_EXISTS) {
            // The Kraken that launched this game publishes its port once; a mapping already there is someone else's
            Kernel32.INSTANCE.CloseHandle(handle);
            throw new IllegalStateException(name + " already exists, so another process is waiting for this game's hook");
        }
        Pointer view = Kernel32.INSTANCE.MapViewOfFile(handle, WinNT.SECTION_MAP_WRITE, 0, 0, block.length);
        if (view == null) {
            int error = Native.getLastError();
            Kernel32.INSTANCE.CloseHandle(handle);
            throw new IllegalStateException("MapViewOfFile " + name + " failed: " + error);
        }
        view.write(0, block, 0, block.length);
        Kernel32.INSTANCE.UnmapViewOfFile(view);
        return new HookPort(handle);
    }

    /**
     * Withdraws the port: the mapping goes once the DLL isn't reading it. Closing it again does nothing.
     */
    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            Kernel32.INSTANCE.CloseHandle(handle);
        }
    }
}
