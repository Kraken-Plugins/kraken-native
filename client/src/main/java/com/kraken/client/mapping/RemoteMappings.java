package com.kraken.client.mapping;

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.kraken.api.ClientBuild;
import com.kraken.api.mapping.Mapping;
import com.kraken.client.KrakenProperties;
import lombok.extern.java.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Level;
import java.util.regex.Pattern;

/**
 * Finds the published mapping for a game build that no bundled mapping covers. The Build workflow publishes every
 * mapping merged to {@code master} to the repository's {@code published-mappings} branch, as
 * {@code v<format>/<sha256>.json} keyed by the exe's lowercase SHA-256, next to {@code <sha256>.json.sig}: the base64
 * of the Ed25519 signature over the exact bytes of the {@code .json}, on one line.
 *
 * <p>A mapping is used only if its signature verifies with one of {@link #PUBLIC_KEYS}, checked before anything is
 * parsed, and it was made from the running exe ({@code sha256}), for its version, in the format this client reads
 * ({@link Mapping#FORMAT}). One that fails a check is ignored with a WARNING naming the reason and never cached.
 *
 * <p>{@link #find} downloads first, so a corrected mapping replaces the cached one, and uses the copy cached under
 * {@code ~/.kraken-native/mappings} only when the download gives no good mapping (offline, not published, rejected).
 * The cached copy goes through the same checks. Requests run on the calling thread, which is the attach thread: the
 * client asks only when no bundled mapping matches the exe.
 */
@Log(topic = "kraken")
@Singleton
public final class RemoteMappings {

    /**
     * Where the published mappings are served from: the {@code published-mappings} branch of the repository.
     */
    public static final URI BASE =
            URI.create("https://raw.githubusercontent.com/Kraken-Plugins/kraken-native/published-mappings/");

    /**
     * The keys a published mapping may be signed with, as base64 X.509 SubjectPublicKeyInfo Ed25519 keys. A key is
     * rotated by shipping a release that trusts both the old and the new key, then switching the signing secret.
     * {@code .github/scripts/publish-mappings.sh} reads the keys from this file and refuses to publish with a key that
     * isn't listed.
     */
    public static final List<String> PUBLIC_KEYS = List.of("MCowBQYDK2VwAyEAqVXMz0t6EpyvABRpJ+22OOUAM1auWJdEDXP5pfyW7ak=");

    /**
     * The largest mapping accepted, downloaded or cached. A mapping is about 25 KB.
     */
    static final int MAX_BYTES = 1 << 20;

    /**
     * How long connecting, and then each whole download, may take.
     */
    static final Duration TIMEOUT = Duration.ofSeconds(10);

    private static final int MAX_SIGNATURE_BYTES = 1024;
    private static final int BUILD_CHARS = 12;
    private static final int REPLACE_ATTEMPTS = 10;
    private static final long REPLACE_RETRY_MS = 25;
    private static final String ED25519 = "Ed25519";
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    private final URI base;
    private final Path cache;
    private final List<String> publicKeys;
    private final String userAgent;

    /**
     * Creates the lookup the client uses: {@link #BASE}, the cache in {@code ~/.kraken-native/mappings} and
     * {@link #PUBLIC_KEYS}.
     */
    @Inject
    RemoteMappings() {
        this(BASE, Path.of(System.getProperty("user.home"), ".kraken-native", "mappings"), PUBLIC_KEYS);
    }

    /**
     * Creates a lookup against another store, cache folder or set of keys. The keys are read when a lookup runs, so a
     * key that can't be read fails that lookup, never the client's start.
     *
     * @param base       the store's address; {@code v<format>/<sha256>.json} is resolved against it
     * @param cache      the folder good downloads are cached in, under {@code v<format>}
     * @param publicKeys the trusted signing keys, as base64 X.509 SubjectPublicKeyInfo Ed25519 keys
     */
    public RemoteMappings(URI base, Path cache, List<String> publicKeys) {
        String address = base.toString();
        this.base = URI.create(address.endsWith("/") ? address : address + "/");
        this.cache = cache;
        this.publicKeys = List.copyOf(publicKeys);
        this.userAgent = "Kraken/" + Objects.requireNonNullElse(KrakenProperties.getVersion(), "unknown");
    }

    /**
     * The published mapping for a build: downloaded and cached, or the cached copy when the download gives none.
     * Blocks for up to about {@link #TIMEOUT} twice (the mapping and its signature) on a slow network.
     *
     * @param build the running exe's build
     * @return the mapping, which has passed every check; empty if none is published, none can be fetched or cached
     *         that passes them, the trusted keys can't be read, or the thread was interrupted
     */
    public Optional<Mapping> find(ClientBuild build) {
        String sha256 = build.sha256().toLowerCase(Locale.ROOT);
        if (!SHA256.matcher(sha256).matches()) {
            log.warning("Not looking for a published mapping: '" + build.sha256() + "' isn't a SHA-256");
            return Optional.empty();
        }
        List<PublicKey> keys;
        try {
            keys = parseKeys(publicKeys);
        } catch (IllegalArgumentException e) {
            log.log(Level.WARNING, "Can't check published mappings, so none is used", e);
            return Optional.empty();
        }
        Optional<Mapping> downloaded;
        try {
            downloaded = download(build, sha256, keys);
        } catch (RuntimeException e) {
            log.log(Level.WARNING, "Could not download the published mapping for " + describe(build), e);
            downloaded = Optional.empty();
        }
        if (downloaded.isPresent()) {
            return downloaded;
        }
        try {
            return cached(build, sha256, keys);
        } catch (RuntimeException e) {
            log.log(Level.WARNING, "Could not read the cached mapping for " + describe(build), e);
            return Optional.empty();
        }
    }

    /**
     * Where the published mapping for a build is cached once downloaded.
     *
     * @param build the build
     * @return {@code <cache>/v<format>/<sha256>.json}; the file may not exist
     */
    public Path cacheFile(ClientBuild build) {
        return cache.resolve("v" + Mapping.FORMAT).resolve(build.sha256().toLowerCase(Locale.ROOT) + ".json");
    }

    /**
     * Downloads, checks and caches the published mapping for a build.
     *
     * @param build  the build
     * @param sha256 its SHA-256, lowercase
     * @param keys   the trusted keys
     * @return the mapping; empty if it isn't published, can't be fetched or fails a check
     */
    private Optional<Mapping> download(ClientBuild build, String sha256, List<PublicKey> keys) {
        String name = "v" + Mapping.FORMAT + "/" + sha256 + ".json";
        HttpClient http = client();
        byte[] json;
        byte[] signature;
        try {
            json = fetch(http, base.resolve(name), MAX_BYTES);
            signature = json == null ? null : fetch(http, base.resolve(name + ".sig"), MAX_SIGNATURE_BYTES);
        } catch (TooLargeException e) {
            log.warning("Ignoring the published mapping for " + describe(build) + ": " + e.getMessage());
            return Optional.empty();
        } catch (IOException e) {
            log.warning("Could not download the published mapping for " + describe(build) + ": " + reason(e));
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } finally {
            http.shutdownNow();
        }
        if (json == null || signature == null) {
            log.info("No mapping is published for " + describe(build) + " yet");
            return Optional.empty();
        }
        Mapping mapping;
        try {
            mapping = check(build, sha256, json, signature, keys);
        } catch (RejectedException e) {
            log.warning("Ignoring the published mapping for " + describe(build) + ": " + e.getMessage());
            return Optional.empty();
        }
        store(sha256, json, signature);
        log.info("Downloaded the published mapping for " + describe(build));
        return Optional.of(mapping);
    }

    /**
     * Reads and checks the cached copy of the published mapping for a build.
     *
     * @param build  the build
     * @param sha256 its SHA-256, lowercase
     * @param keys   the trusted keys
     * @return the mapping; empty if there's no cached copy or it fails a check
     */
    private Optional<Mapping> cached(ClientBuild build, String sha256, List<PublicKey> keys) {
        Path json = cacheFile(build);
        if (!Files.isRegularFile(json)) {
            return Optional.empty();
        }
        Path signature = json.resolveSibling(json.getFileName() + ".sig");
        try {
            if (Files.size(json) > MAX_BYTES) {
                throw new RejectedException("it is larger than " + MAX_BYTES + " bytes");
            }
            if (!Files.isRegularFile(signature) || Files.size(signature) > MAX_SIGNATURE_BYTES) {
                throw new RejectedException("it has no signature next to it");
            }
            Mapping mapping = check(build, sha256, Files.readAllBytes(json), Files.readAllBytes(signature), keys);
            log.info("Using the cached mapping for " + describe(build) + " from " + json);
            return Optional.of(mapping);
        } catch (RejectedException e) {
            log.warning("Ignoring the cached mapping for " + describe(build) + " in " + json + ": " + e.getMessage());
        } catch (IOException e) {
            log.warning("Could not read the cached mapping for " + describe(build) + " in " + json + ": " + reason(e));
        }
        return Optional.empty();
    }

    /**
     * Checks a mapping and its signature: the signature first, then the mapping's build and format.
     *
     * @param build         the running exe's build
     * @param sha256        its SHA-256, lowercase
     * @param json          the mapping file's bytes
     * @param signatureText the signature file's bytes: base64 on one line
     * @param keys          the trusted keys
     * @return the parsed mapping
     * @throws RejectedException naming the first check that failed
     */
    private static Mapping check(ClientBuild build, String sha256, byte[] json, byte[] signatureText,
                                 List<PublicKey> keys) throws RejectedException {
        byte[] signature;
        try {
            signature = Base64.getDecoder().decode(new String(signatureText, StandardCharsets.US_ASCII).strip());
        } catch (IllegalArgumentException e) {
            throw new RejectedException("its signature isn't base64");
        }
        if (!verifies(json, signature, keys)) {
            throw new RejectedException("its signature doesn't verify with a trusted key");
        }
        Mapping mapping;
        try {
            mapping = Mapping.parse(json);
        } catch (RuntimeException e) {
            throw new RejectedException("it can't be read: " + e.getMessage());
        }
        if (!mapping.sha256().equalsIgnoreCase(sha256)) {
            throw new RejectedException("it was made from another osclient.exe (build " + shortHash(mapping.sha256())
                    + ")");
        }
        if (!mapping.version().equals(build.version())) {
            throw new RejectedException("it is for client " + mapping.version());
        }
        if (mapping.format() != Mapping.FORMAT) {
            throw new RejectedException("it is in mapping format " + mapping.format() + ", and this Kraken reads format "
                    + Mapping.FORMAT);
        }
        return mapping;
    }

    /**
     * Whether a signature over some bytes verifies with any trusted key.
     *
     * @param data      the signed bytes
     * @param signature the raw Ed25519 signature
     * @param keys      the trusted keys
     * @return true if one of the keys verifies it
     */
    private static boolean verifies(byte[] data, byte[] signature, List<PublicKey> keys) {
        for (PublicKey key : keys) {
            try {
                Signature verifier = Signature.getInstance(ED25519);
                verifier.initVerify(key);
                verifier.update(data);
                if (verifier.verify(signature)) {
                    return true;
                }
            } catch (GeneralSecurityException e) {
                // A malformed signature fails with this key as with any other
            }
        }
        return false;
    }

    /**
     * Caches a good download, each file written whole to a temporary file and moved over the old one, so another
     * client reading the folder never sees half a file.
     *
     * @param sha256    the build's SHA-256, lowercase
     * @param json      the mapping file's bytes
     * @param signature the signature file's bytes
     */
    private void store(String sha256, byte[] json, byte[] signature) {
        Path folder = cache.resolve("v" + Mapping.FORMAT);
        try {
            Files.createDirectories(folder);
            write(folder.resolve(sha256 + ".json"), json);
            write(folder.resolve(sha256 + ".json.sig"), signature);
        } catch (IOException e) {
            log.log(Level.WARNING, "Could not cache the published mapping in " + folder, e);
        }
    }

    /**
     * Replaces a file's contents through a temporary file in the same folder. A refused replace is tried again for a
     * moment, as Windows refuses it while another program briefly has the file open.
     *
     * @param file  the file
     * @param bytes its new contents
     * @throws IOException if the file can't be written or replaced
     */
    private static void write(Path file, byte[] bytes) throws IOException {
        Path temp = Files.createTempFile(file.getParent(), file.getFileName() + ".", ".tmp");
        try {
            Files.write(temp, bytes);
            for (int attempt = 1; ; attempt++) {
                try {
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                    return;
                } catch (FileSystemException e) {
                    if (attempt == REPLACE_ATTEMPTS) {
                        throw e;
                    }
                    try {
                        Thread.sleep(REPLACE_RETRY_MS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw e;
                    }
                }
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Fetches one file of the store.
     *
     * @param http the client to fetch with
     * @param uri  the file's address
     * @param cap  the most bytes accepted
     * @return the body, or null if the store answered 404
     * @throws TooLargeException    if the body is larger than {@code cap}
     * @throws IOException          if the file can't be fetched, takes longer than {@link #TIMEOUT}, or the store
     *                              answered anything but 200 or 404
     * @throws InterruptedException if the thread was interrupted while waiting
     */
    private byte[] fetch(HttpClient http, URI uri, int cap) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(TIMEOUT)
                .header("User-Agent", userAgent)
                .GET()
                .build();
        CompletableFuture<HttpResponse<byte[]>> pending = http.sendAsync(request, info -> info.statusCode() == 200
                ? new CappedBody(cap)
                : HttpResponse.BodySubscribers.replacing(null));
        HttpResponse<byte[]> response;
        try {
            response = pending.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            pending.cancel(true);
            throw new HttpTimeoutException("no answer from " + uri.getHost() + " within " + TIMEOUT.toSeconds() + " s");
        } catch (InterruptedException e) {
            pending.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
                if (cause instanceof TooLargeException tooLarge) {
                    throw tooLarge;
                }
            }
            Throwable cause = e.getCause();
            while (cause instanceof CompletionException && cause.getCause() != null) {
                cause = cause.getCause();
            }
            throw cause instanceof IOException io ? io : new IOException(cause);
        }
        if (response.statusCode() == 404) {
            return null;
        }
        if (response.statusCode() != 200) {
            throw new IOException(uri.getHost() + " answered " + response.statusCode() + " for " + uri.getPath());
        }
        return response.body();
    }

    /**
     * A client for one lookup, shut down after it, so a client that never looks keeps no network threads.
     *
     * @return the client: {@link #TIMEOUT} to connect, following redirects, through the default proxy selector
     *         ({@code https.proxyHost} or {@code java.net.useSystemProxies})
     */
    private static HttpClient client() {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NORMAL);
        ProxySelector proxies = ProxySelector.getDefault();
        if (proxies != null) {
            builder.proxy(proxies);
        }
        return builder.build();
    }

    /**
     * Reads trusted keys.
     *
     * @param publicKeys the keys as base64 X.509 SubjectPublicKeyInfo Ed25519 keys
     * @return the keys
     * @throws IllegalArgumentException if a key isn't an Ed25519 public key in that form, or the runtime has no Ed25519
     */
    static List<PublicKey> parseKeys(List<String> publicKeys) {
        List<PublicKey> parsed = new ArrayList<>();
        try {
            KeyFactory factory = KeyFactory.getInstance(ED25519);
            for (String key : publicKeys) {
                parsed.add(factory.generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(key.strip()))));
            }
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalArgumentException("a trusted mapping key isn't a base64 X.509 Ed25519 public key, or this "
                    + "Java has no Ed25519", e);
        }
        return List.copyOf(parsed);
    }

    private static String describe(ClientBuild build) {
        return "client " + build.version() + " (build " + shortHash(build.sha256()) + ")";
    }

    private static String shortHash(String sha256) {
        return sha256.substring(0, Math.min(BUILD_CHARS, sha256.length())).toLowerCase(Locale.ROOT);
    }

    private static String reason(IOException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }

    /**
     * Collects a response body into a byte array, failing with {@link TooLargeException} as soon as it grows past
     * the cap, so an oversized body is never held whole.
     */
    private static final class CappedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> body = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final int cap;
        private Flow.Subscription subscription;

        /**
         * Creates the collector.
         *
         * @param cap the most bytes accepted
         */
        CappedBody(int cap) {
            this.cap = cap;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return body;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            subscription.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (body.isDone()) {
                return;
            }
            for (ByteBuffer buffer : buffers) {
                if (bytes.size() + buffer.remaining() > cap) {
                    subscription.cancel();
                    body.completeExceptionally(new TooLargeException("it is larger than " + cap + " bytes"));
                    return;
                }
                byte[] chunk = new byte[buffer.remaining()];
                buffer.get(chunk);
                bytes.write(chunk, 0, chunk.length);
            }
        }

        @Override
        public void onError(Throwable throwable) {
            body.completeExceptionally(throwable);
        }

        @Override
        public void onComplete() {
            body.complete(bytes.toByteArray());
        }
    }

    /**
     * A download larger than its cap.
     */
    private static final class TooLargeException extends IOException {

        /**
         * Creates the exception.
         *
         * @param message what was too large
         */
        TooLargeException(String message) {
            super(message);
        }
    }

    /**
     * A mapping that failed a check, with the reason.
     */
    private static final class RejectedException extends Exception {

        /**
         * Creates the exception.
         *
         * @param reason why the mapping can't be used, e.g. "its signature doesn't verify with a trusted key"
         */
        RejectedException(String reason) {
            super(reason);
        }
    }
}
