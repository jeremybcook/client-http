package io.github.jeremybcook.client;

import static org.junit.Assert.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

public class HttpRequestTest {
    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> method = new AtomicReference<>();
    private final AtomicReference<String> query = new AtomicReference<>();
    private final AtomicReference<String> header = new AtomicReference<>();
    private final AtomicReference<String> otherHeader = new AtomicReference<>();
    private final AtomicReference<byte[]> body = new AtomicReference<>();

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/echo", exchange -> {
            method.set(exchange.getRequestMethod());
            query.set(exchange.getRequestURI().getRawQuery());
            header.set(exchange.getRequestHeaders().getFirst("X-Example"));
            otherHeader.set(exchange.getRequestHeaders().getFirst("X-Other"));
            body.set(exchange.getRequestBody().readAllBytes());
            byte[] result = "one\ncaf\u00e9".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=UTF-8");
            exchange.getResponseHeaders().add("X-Result", "first");
            exchange.getResponseHeaders().add("X-Result", "second");
            exchange.sendResponseHeaders(201, result.length);
            exchange.getResponseBody().write(result);
            exchange.close();
        });
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(1000);
                exchange.sendResponseHeaders(200, -1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.createContext("/slow-body", exchange -> {
            try {
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write('a');
                exchange.getResponseBody().flush();
                Thread.sleep(1000);
                exchange.getResponseBody().write('b');
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.createContext("/slow-error", exchange -> {
            try {
                exchange.sendResponseHeaders(400, 2);
                exchange.getResponseBody().write('a');
                exchange.getResponseBody().flush();
                Thread.sleep(1000);
                exchange.getResponseBody().write('b');
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        server.createContext("/error", exchange -> {
            byte[] result = "first error\ncaf\u00e9".getBytes(StandardCharsets.ISO_8859_1);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=ISO-8859-1");
            exchange.getResponseHeaders().add("X-Error", "details");
            exchange.sendResponseHeaders(400, result.length);
            exchange.getResponseBody().write(result);
            exchange.close();
        });
        server.createContext("/empty-error", exchange -> {
            exchange.sendResponseHeaders(503, -1);
            exchange.close();
        });
        server.createContext("/invalid-charset", exchange -> {
            byte[] result = "details".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=invalid-charset");
            exchange.sendResponseHeaders(400, result.length);
            exchange.getResponseBody().write(result);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @Test
    public void exposesErrorResponsesForRequestAndConvenienceMethods() throws Exception {
        Http client = new Http.Builder().build();
        try {
            client.request().url(baseUrl + "/error").post();
            fail("A non-2xx response must fail");
        } catch (Http.ResponseException expected) {
            assertEquals("HTTP request failed with status 400: first error\ncaf\u00e9", expected.getMessage());
            assertEquals(400, expected.getResponse().getStatusCode());
            assertEquals("first error\ncaf\u00e9", expected.getResponse().getBody());
            assertEquals(Arrays.asList("details"), expected.getResponse().getHeaders().get("x-error"));
            assertArrayEquals("first error\ncaf\u00e9".getBytes(StandardCharsets.ISO_8859_1),
                expected.getResponse().getBytes());
        }
        try {
            client.get(baseUrl + "/empty-error");
            fail("A non-2xx response without a body must fail");
        } catch (Http.ResponseException expected) {
            assertEquals("HTTP request failed with status 503", expected.getMessage());
            assertEquals("", expected.getResponse().getBody());
        }
        try {
            client.get(baseUrl + "/invalid-charset");
            fail("An invalid response charset must not hide the HTTP error");
        } catch (Http.ResponseException expected) {
            assertEquals(400, expected.getResponse().getStatusCode());
            assertTrue(expected.getMessage().contains("could not be decoded"));
            assertArrayEquals("details".getBytes(StandardCharsets.UTF_8), expected.getResponse().getBytes());
        }
    }

    @After
    public void stopServer() {
        server.stop(0);
    }

    @Test
    public void combinesClientAndRequestHeadersAndEncodesQuery() throws Exception {
        Http client = new Http.Builder()
            .headers().header("X-Example", "default").header("X-Other", "kept").done()
            .build();
        Http.Response response = client.request().url(baseUrl + "/echo?original=yes")
            .query().param("search", "a & b").param("tag", "one").param("tag", "two").done()
            .headers().header("x-example", "request").done().get();
        assertEquals("GET", method.get());
        assertEquals("original=yes&search=a+%26+b&tag=one&tag=two", query.get());
        assertEquals("request", header.get());
        assertEquals("kept", otherHeader.get());
        assertEquals(201, response.getStatusCode());
        assertEquals("one\ncaf\u00e9", response.getBody());
        assertEquals(Arrays.asList("first", "second"), response.getHeaders().get("x-result"));
        client.request().url(baseUrl + "/echo").get();
        assertEquals("default", header.get());
        assertFalse(client.debug().contains("default"));
    }

    @Test
    public void supportsTextAndBinaryBodiesAndMethods() throws Exception {
        Http client = new Http.Builder().build();
        Http.Response result = client.request().url(baseUrl + "/echo").body("caf\u00e9").post();
        assertEquals("POST", method.get());
        assertArrayEquals("caf\u00e9".getBytes(StandardCharsets.UTF_8), body.get());
        byte[] bytes = { 0, (byte) 255 };
        client.request().url(baseUrl + "/echo").body(bytes).patch();
        assertEquals("PATCH", method.get());
        assertArrayEquals(bytes, body.get());
        byte[] received = result.getBytes();
        received[0] = 0;
        assertEquals("one\ncaf\u00e9", result.getBody());
        client.request().url(baseUrl + "/echo").put();
        assertEquals("PUT", method.get());
        client.request().url(baseUrl + "/echo").delete();
        assertEquals("DELETE", method.get());
        assertEquals("onecaf\u00e9", client.get(baseUrl + "/echo"));
        try {
            client.request().url(baseUrl + "/echo").body("x").get();
            fail("GET body must not be silently ignored");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("body"));
        }
    }

    @Test
    public void rejectsInvalidHeadersAndUnfinishedNestedBuilders() throws Exception {
        try {
            new Http.Builder().headers().header("X-Bad", "value\r\nother");
            fail("Header injection must fail");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("header"));
        }
        Http.Builder builder = new Http.Builder();
        builder.headers().header("X-Example", "value");
        try {
            builder.build();
            fail("Unfinished client headers must fail");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("done()"));
        }
        Http.Request request = new Http.Builder().build().request().url(baseUrl + "/echo");
        request.query().param("x", "y");
        try {
            request.get();
            fail("Unfinished query must fail");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("done()"));
        }
    }

    @Test
    public void sslAndTimeoutBuildersRequireCompletion() {
        Http.Builder sslBuilder = new Http.Builder();
        Http.SslBuilder ssl = sslBuilder.ssl();
        try {
            sslBuilder.build();
            fail("Unfinished SSL builder must fail");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("ssl"));
        }
        try {
            sslBuilder.trustStore("other");
            fail("Flat SSL configuration must not overwrite an unfinished builder");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("ssl"));
        }
        ssl.done();
        try {
            ssl.done();
            fail("Completed SSL builder must not attach twice");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("complete"));
        }

        Http.Builder timeoutBuilder = new Http.Builder();
        Http.TimeoutsBuilder timeouts = timeoutBuilder.timeouts().request(Duration.ofSeconds(1));
        try {
            timeoutBuilder.build();
            fail("Unfinished timeouts builder must fail");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("timeouts"));
        }
        try {
            timeoutBuilder.connectTimeout(Duration.ofSeconds(1));
            fail("Flat timeout configuration must not overwrite an unfinished builder");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("timeouts"));
        }
        timeouts.done().build();
        try {
            timeouts.done();
            fail("Completed timeouts builder must not attach twice");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("complete"));
        }
    }

    @Test
    public void preventsAuthorizationConflictsAndUnsafeRedirects() throws Exception {
        Http client = new Http.Builder()
            .auth(Auth.BEARER_TOKEN).token("token").done().build();
        try {
            client.request().url("https://example.com").headers()
                .header("authorization", "ApiKey key").done().get();
            fail("Authorization must not override configured authentication");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("conflicts"));
        }
        try {
            new Http.Builder().headers().header("Authorization", "ApiKey key").done()
                .build().get(baseUrl + "/echo");
            fail("Authorization must not be sent over HTTP");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("HTTPS"));
        }
        try {
            new Http.Builder().followRedirects(true)
                .headers().header("X-Key", "secret").done().build().get(baseUrl + "/echo");
            fail("Custom headers must not follow redirects");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Redirects"));
        }
    }

    @Test
    public void requestTimeoutAbortsSlowRequest() throws Exception {
        Http client = new Http.Builder()
            .timeouts().connect(Duration.ofSeconds(2)).done()
            .timeouts().request(Duration.ofMillis(100)).done()
            .build();
        for (String endpoint : new String[] { "/slow-error", "/slow-body", "/slow" }) {
            try {
                client.request().url(baseUrl + endpoint).get();
                fail("Slow request must time out");
            } catch (SocketTimeoutException expected) {
                assertTrue(expected.getMessage().contains("timed out"));
            }
        }
        try {
            new Http.Builder().timeouts().connect(Duration.ZERO);
            fail("Zero timeout must fail");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("connectTimeout"));
        }
    }

    @Test
    public void trustStoreDoesNotChangeJvmProperties() throws Exception {
        Path store = Files.createTempFile("http-test-truststore", ".p12");
        String oldStore = System.getProperty("javax.net.ssl.trustStore");
        String oldPassword = System.getProperty("javax.net.ssl.trustStorePassword");
        try {
            KeyStore keys = KeyStore.getInstance(KeyStore.getDefaultType());
            keys.load(null, "test-password".toCharArray());
            try (java.io.OutputStream out = Files.newOutputStream(store)) {
                keys.store(out, "test-password".toCharArray());
            }
            Http client = new Http.Builder().trustStore(store.toString())
                .trustStorePassword("test-password").build();
            client.get(baseUrl + "/echo");
            assertEquals(oldStore, System.getProperty("javax.net.ssl.trustStore"));
            assertEquals(oldPassword, System.getProperty("javax.net.ssl.trustStorePassword"));
        } finally {
            Files.deleteIfExists(store);
        }
    }

    @Test
    public void scopedTrustStoreAcceptsItsCertificateWithoutChangingOtherClients() throws Exception {
        Path directory = Files.createTempDirectory("http-tls-test");
        Path serverStore = directory.resolve("server.p12");
        Path trustStore = directory.resolve("trust.p12");
        HttpsServer https = null;
        try {
            String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                "-genkeypair", "-alias", "server", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "1", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1",
                "-storetype", "PKCS12", "-keystore", serverStore.toString(),
                "-storepass", "test-password", "-keypass", "test-password", "-noprompt")
                .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(output, 0, process.waitFor());

            KeyStore keys = KeyStore.getInstance("PKCS12");
            try (java.io.InputStream in = Files.newInputStream(serverStore)) {
                keys.load(in, "test-password".toCharArray());
            }
            Certificate certificate = keys.getCertificate("server");
            KeyStore trusted = KeyStore.getInstance("PKCS12");
            trusted.load(null, "test-password".toCharArray());
            trusted.setCertificateEntry("server", certificate);
            try (java.io.OutputStream out = Files.newOutputStream(trustStore)) {
                trusted.store(out, "test-password".toCharArray());
            }
            KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            managers.init(keys, "test-password".toCharArray());
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(managers.getKeyManagers(), null, null);
            https = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            https.setHttpsConfigurator(new HttpsConfigurator(context));
            https.createContext("/", exchange -> {
                header.set(exchange.getRequestHeaders().getFirst("Authorization"));
                byte[] result = "secure".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, result.length);
                exchange.getResponseBody().write(result);
                exchange.close();
            });
            https.start();
            String url = "https://127.0.0.1:" + https.getAddress().getPort() + "/";
            Http client = new Http.Builder()
                .ssl().trustStore(trustStore.toString()).trustStorePassword("test-password").done()
                .build();
            assertEquals("secure", client.get(url));
            assertEquals("secure", client.request().url(url).headers()
                .header("Authorization", "ApiKey test-key").done().post().getBody());
            assertEquals("ApiKey test-key", header.get());
            try {
                new Http.Builder().build().get(url);
                fail("Another client must not inherit the custom trust store");
            } catch (javax.net.ssl.SSLHandshakeException expected) {
                assertNotNull(expected);
            }
        } finally {
            if (https != null) {
                https.stop(0);
            }
            Files.deleteIfExists(serverStore);
            Files.deleteIfExists(trustStore);
            Files.deleteIfExists(directory);
        }
    }
}
