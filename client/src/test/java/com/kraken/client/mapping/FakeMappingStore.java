package com.kraken.client.mapping;

import com.kraken.api.mapping.Mapping;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * A published mapping store on a loopback HTTP server, laid out as the real one ({@code v<format>/<sha256>.json} and
 * its {@code .sig}), signing with an Ed25519 key pair made for the test. A file it doesn't have is a 404.
 */
public final class FakeMappingStore implements AutoCloseable {
    private static final String PREFIX = "/store/";

    private final HttpServer server;
    private final KeyPair keys;
    private final Map<String, Response> files = new ConcurrentHashMap<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> userAgents = new CopyOnWriteArrayList<>();
    private volatile Consumer<String> listener = path -> {
    };

    /**
     * Starts an empty store on a free loopback port.
     *
     * @throws IOException              if the server can't start
     * @throws GeneralSecurityException if the JDK can't make an Ed25519 key pair
     */
    public FakeMappingStore() throws IOException, GeneralSecurityException {
        this.keys = newKeyPair();
        this.server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    /**
     * A new Ed25519 key pair.
     *
     * @return the key pair
     * @throws GeneralSecurityException if the JDK can't make one
     */
    public static KeyPair newKeyPair() throws GeneralSecurityException {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    /**
     * A small mapping file.
     *
     * @param version the client version it is for
     * @param sha256  the exe it was made from
     * @param format  its format number
     * @return the file's bytes
     */
    public static byte[] mapping(String version, String sha256, int format) {
        return ("{\n  \"version\": \"" + version + "\",\n  \"sha256\": \"" + sha256 + "\",\n  \"format\": " + format
                + ",\n  \"globals\": {\n    \"client\": \"0xeb1030\"\n  }\n}\n").getBytes(StandardCharsets.UTF_8);
    }

    /**
     * A signature file: the base64 of an Ed25519 signature over some bytes, on one line.
     *
     * @param keyPair the key pair to sign with
     * @param data    the signed bytes
     * @return the signature file's bytes
     * @throws GeneralSecurityException if the signature can't be made
     */
    public static byte[] signature(KeyPair keyPair, byte[] data) throws GeneralSecurityException {
        Signature signer = Signature.getInstance("Ed25519");
        signer.initSign(keyPair.getPrivate());
        signer.update(data);
        return Base64.getEncoder().encode(signer.sign());
    }

    /**
     * A signature file made with the store's own key, which a lookup from {@link #remote} trusts.
     *
     * @param data the signed bytes
     * @return the signature file's bytes
     * @throws GeneralSecurityException if the signature can't be made
     */
    public byte[] sign(byte[] data) throws GeneralSecurityException {
        return signature(keys, data);
    }

    /**
     * The store's address, the base the files' paths resolve against.
     *
     * @return the address, ending in {@code /}
     */
    public URI base() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + PREFIX);
    }

    /**
     * The store's signing key.
     *
     * @return the public key as a base64 X.509 SubjectPublicKeyInfo
     */
    public String publicKey() {
        return Base64.getEncoder().encodeToString(keys.getPublic().getEncoded());
    }

    /**
     * A lookup against this store that trusts its key.
     *
     * @param cache the cache folder
     * @return the lookup
     */
    public RemoteMappings remote(Path cache) {
        return new RemoteMappings(base(), cache, List.of(publicKey()));
    }

    /**
     * Publishes a mapping signed with the store's key, in the format this client reads, replacing any published for
     * the same exe.
     *
     * @param sha256 the exe the mapping is for, which names the files
     * @param json   the mapping file's bytes
     * @throws GeneralSecurityException if it can't be signed
     */
    public void publish(String sha256, byte[] json) throws GeneralSecurityException {
        publish(sha256, json, signature(keys, json));
    }

    /**
     * Publishes a mapping with a given signature file, in the format this client reads.
     *
     * @param sha256    the exe the mapping is for, which names the files
     * @param json      the mapping file's bytes
     * @param signature the signature file's bytes
     */
    public void publish(String sha256, byte[] json, byte[] signature) {
        String name = path(sha256);
        put(name, 200, json);
        put(name + ".sig", 200, signature);
    }

    /**
     * Serves a file.
     *
     * @param path   the path under the store's base, e.g. {@code v1/<sha256>.json}
     * @param status the status to answer with
     * @param body   the body
     */
    public void put(String path, int status, byte[] body) {
        files.put(path, new Response(status, body));
    }

    /**
     * The path of the mapping for an exe, in the format this client reads.
     *
     * @param sha256 the exe's SHA-256
     * @return {@code v<format>/<sha256>.json}
     */
    public static String path(String sha256) {
        return "v" + Mapping.FORMAT + "/" + sha256 + ".json";
    }

    /**
     * The paths requested so far, in order.
     *
     * @return the paths under the store's base
     */
    public List<String> requests() {
        return List.copyOf(requests);
    }

    /**
     * The User-Agent of each request so far, in order.
     *
     * @return the headers
     */
    public List<String> userAgents() {
        return List.copyOf(userAgents);
    }

    /**
     * Runs a listener on each request, on the server's thread, before the store looks the file up.
     *
     * @param listener takes the requested path under the store's base
     */
    public void onRequest(Consumer<String> listener) {
        this.listener = listener;
    }

    @Override
    public void close() {
        server.stop(0);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            String path = exchange.getRequestURI().getPath();
            path = path.startsWith(PREFIX) ? path.substring(PREFIX.length()) : path;
            requests.add(path);
            userAgents.add(String.valueOf(exchange.getRequestHeaders().getFirst("User-Agent")));
            listener.accept(path);
            Response response = files.get(path);
            if (response == null) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            exchange.sendResponseHeaders(response.status(), response.body().length == 0 ? -1 : response.body().length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(response.body());
            }
        }
    }

    private record Response(int status, byte[] body) {
    }
}
