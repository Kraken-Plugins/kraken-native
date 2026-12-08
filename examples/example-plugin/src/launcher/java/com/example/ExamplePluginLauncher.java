package com.example;

import com.kraken.client.KrakenClient;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Starts Kraken and the game with {@link ExamplePlugin} loaded alongside the built-in plugins. {@code ./gradlew
 * runKraken} runs it, and an IDE can run or debug it as it would any {@code main}.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ExamplePluginLauncher {

    /**
     * Starts Kraken.
     *
     * @param args Kraken's command line: {@code --developer-mode} for the plugins marked for developers, and the
     *             game's {@code osclient.exe} when it isn't in the Jagex Launcher's folder
     * @throws Exception if Kraken's window can't be built
     */
    public static void main(String[] args) throws Exception {
        KrakenClient.launch(args, ExamplePlugin.class);
    }
}
