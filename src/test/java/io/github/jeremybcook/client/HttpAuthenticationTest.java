package io.github.jeremybcook.client;

import static org.junit.Assert.*;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.HttpClientBuilder;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.sun.net.httpserver.HttpServer;

public class HttpAuthenticationTest {
    private HttpServer server;
    private String baseUrl;
    private final AtomicInteger redirectedRequests = new AtomicInteger();

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/echo", exchange -> {
            String header = exchange.getRequestHeaders().getFirst("Authorization");
            byte[] body = (exchange.getRequestMethod() + ":" + header).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/denied", exchange -> {
            exchange.sendResponseHeaders(401, -1);
            exchange.close();
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", baseUrl + "/target");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/target", exchange -> {
            redirectedRequests.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @After
    public void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void bearerRequiresHttpsAndDoesNotExposeTokenInDebug() {
        Http.Authentication bearer = Http.Authentication.bearer("example-token");
        HttpGet secure = new HttpGet("https://example.com");
        bearer.configure(HttpClientBuilder.create(), secure);
        assertEquals("Bearer example-token", secure.getFirstHeader("Authorization").getValue());
        assertFalse(new Http.Builder().authentication(bearer).build().debug().contains("example-token"));
        try {
            bearer.configure(HttpClientBuilder.create(), new HttpGet("http://example.com"));
            fail("Bearer authentication must require HTTPS");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("HTTPS"));
        }
        try {
            Http.Authentication.bearer("invalid\r\ntoken");
            fail("Invalid token should be rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("bearer token"));
        }
    }

    @Test
    public void nestedAuthSupportsBasicBearerAndNone() throws Exception {
        Http.Authentication basic = new Auth.Builder<Object>(Auth.BASIC_AUTH)
            .username("user").password("pass").build();
        HttpGet secure = new HttpGet("https://example.com");
        basic.configure(HttpClientBuilder.create(), secure);
        assertEquals("Basic dXNlcjpwYXNz", secure.getFirstHeader("Authorization").getValue());

        Http client = new Http.Builder()
            .auth(Auth.BEARER_TOKEN).token("example-token").done()
            .auth(Auth.NONE).done()
            .build();
        assertEquals("GET:null", client.get(baseUrl + "/echo"));

        Http bearer = new Http.Builder().auth(Auth.BEARER_TOKEN).token("example-token").done().build();
        try {
            bearer.get(baseUrl + "/echo");
            fail("Nested bearer auth must be applied and require HTTPS");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("HTTPS"));
        }

        Http basicClient = new Http.Builder()
            .auth(Auth.BASIC_AUTH).username("user").password("pass").done().build();
        try {
            basicClient.get(baseUrl + "/echo");
            fail("Nested basic auth must be applied and require HTTPS");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("HTTPS"));
        }
    }

    @Test
    public void validatesNestedAuthAndRejectsDeferredWindowsAuth() {
        try {
            new Http.Builder().auth(Auth.BASIC_AUTH).username("user").done();
            fail("Missing password should fail");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("password"));
        }
        try {
            new Http.Builder().auth(Auth.NONE).token("unexpected").done();
            fail("No-auth credentials should fail");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("credentials"));
        }
        try {
            new Http.Builder().auth(Auth.WINDOWS).done();
            fail("Windows authentication has not been implemented");
        } catch (UnsupportedOperationException expected) {
            assertTrue(expected.getMessage().contains("not implemented"));
        }
    }

    @Test
    public void supportsNoAuthenticationAndConfiguresEveryMethod() throws Exception {
        assertEquals("GET:null", new Http.Builder().build().get(baseUrl + "/echo"));
        Http client = new Http.Builder()
            .authentication((builder, request) -> request.setHeader("Authorization", "Custom test"))
            .build();
        assertEquals("GET:Custom test", client.get(baseUrl + "/echo"));
        assertEquals("POST:Custom test", client.post(baseUrl + "/echo", "{}"));
        assertEquals("PUT:Custom test", client.put(baseUrl + "/echo", "{}"));
    }

    @Test
    public void changesAuthenticationForSubsequentRequests() throws Exception {
        Http client = new Http.Builder()
            .authentication((builder, request) -> request.setHeader("Authorization", "First"))
            .build();
        assertEquals("GET:First", client.get(baseUrl + "/echo"));
        client.setAuthentication((builder, request) -> request.setHeader("Authorization", "Second"));
        assertEquals("GET:Second", client.get(baseUrl + "/echo"));
        client.setAuthentication(null);
        assertEquals("GET:null", client.get(baseUrl + "/echo"));
    }

    @Test
    public void reportsHttpErrorsAndDoesNotFollowAuthenticatedRedirects() throws Exception {
        Http client = new Http.Builder()
            .authentication((builder, request) -> request.setHeader("Authorization", "Custom test"))
            .build();
        for (String endpoint : new String[] { "/denied", "/redirect" }) {
            try {
                client.get(baseUrl + endpoint);
                fail("Non-success status should fail");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains(endpoint.equals("/denied") ? "401" : "302"));
            }
        }
        try {
            new Http.Builder().headers().header("X-Key", "secret").done()
                .build().get(baseUrl + "/redirect");
            fail("Custom headers must not follow redirects by default");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("302"));
        }
        assertEquals(0, redirectedRequests.get());
    }
}
