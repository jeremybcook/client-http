package io.github.jeremybcook.client;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import javax.net.ssl.SSLContext;

import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpDelete;
import org.apache.http.client.methods.HttpEntityEnclosingRequestBase;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPatch;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpPut;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.client.utils.URIBuilder;
import org.apache.http.entity.ByteArrayEntity;
import org.apache.http.entity.ContentType;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.ssl.SSLContexts;
import org.apache.http.util.EntityUtils;

import io.github.jeremybcook.nestedbuilder.NestedBuilder;

public class Http {
    private static final String DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/58.0.3029.110 Safari/537.3";
    private static final String DEFAULT_CONTENT_TYPE = "application/json; charset=utf-8";
    private static final ScheduledThreadPoolExecutor TIMEOUTS = createTimeoutExecutor();

    private final String userAgent;
    private final String contentType;
    private final Map<String, String> headers;
    private final SSLContext sslContext;
    private final int connectTimeoutMillis;
    private final long requestTimeoutMillis;
    private final Boolean followRedirects;
    private volatile Authentication authentication;

    @FunctionalInterface
    public interface Authentication {
        void configure(HttpClientBuilder client, HttpRequestBase request);

        static Authentication bearer(String token) {
            if (token == null || token.isBlank() || token.chars().anyMatch(Character::isWhitespace)) {
                throw new IllegalArgumentException("A bearer token without whitespace is required");
            }
            return (client, request) -> {
                requireHttps(request, "Bearer authentication");
                request.setHeader("Authorization", "Bearer " + token);
            };
        }

        static Authentication basic(String username, String password) {
            if (username == null || username.isBlank() || username.contains(":") || password == null) {
                throw new IllegalArgumentException("A username without ':' and a password are required");
            }
            String credentials = Base64.getEncoder().encodeToString(
                (username + ":" + password).getBytes(StandardCharsets.UTF_8));
            return (client, request) -> {
                requireHttps(request, "Basic authentication");
                request.setHeader("Authorization", "Basic " + credentials);
            };
        }
    }

    private Http(OptionsBuilder<?, ?> builder) {
        userAgent = builder.userAgent;
        contentType = builder.contentType;
        headers = immutableHeaders(builder.headers);
        connectTimeoutMillis = builder.connectTimeoutMillis;
        requestTimeoutMillis = builder.requestTimeoutMillis;
        followRedirects = builder.followRedirects;
        authentication = builder.authentication;
        if (builder.trustStore == null) {
            if (builder.trustStorePassword != null) {
                throw new IllegalStateException("trustStore is required when trustStorePassword is set");
            }
            sslContext = null;
        } else {
            try {
                char[] password = builder.trustStorePassword == null ? null : builder.trustStorePassword.toCharArray();
                sslContext = SSLContexts.custom().loadTrustMaterial(new File(builder.trustStore), password).build();
            } catch (java.security.GeneralSecurityException | IOException e) {
                throw new IllegalStateException("Unable to load trust store", e);
            }
        }
    }

    public void setAuthentication(Authentication authentication) {
        this.authentication = authentication;
    }

    public abstract static class OptionsBuilder<B extends OptionsBuilder<B, R>, R> extends NestedBuilder<B, R> {
        private String userAgent = DEFAULT_USER_AGENT;
        private String contentType = DEFAULT_CONTENT_TYPE;
        private String trustStore;
        private String trustStorePassword;
        private int connectTimeoutMillis;
        private long requestTimeoutMillis;
        private Boolean followRedirects;
        private Map<String, String> headers = newHeaders();
        private Authentication authentication;
        private boolean authPending;
        private boolean headersPending;
        private boolean sslPending;
        private boolean timeoutsPending;

        protected abstract B self();

        protected final Http buildHttp() {
            requireComplete(authPending, "auth");
            requireComplete(headersPending, "headers");
            requireComplete(sslPending, "ssl");
            requireComplete(timeoutsPending, "timeouts");
            return new Http(this);
        }

        public B userAgent(String value) {
            validateHeader("User-Agent", value);
            userAgent = value;
            return self();
        }

        public B contentType(String value) {
            validateHeader("Content-Type", value);
            contentType = value;
            return self();
        }

        public B trustStore(String path) {
            requireComplete(sslPending, "ssl");
            validateTrustStore(path);
            trustStore = path;
            return self();
        }

        public B trustStorePassword(String password) {
            requireComplete(sslPending, "ssl");
            validateTrustStorePassword(password);
            trustStorePassword = password;
            return self();
        }

        public B connectTimeout(Duration duration) {
            requireComplete(timeoutsPending, "timeouts");
            connectTimeoutMillis = timeoutMillis(duration, "connectTimeout");
            return self();
        }

        public B requestTimeout(Duration duration) {
            requireComplete(timeoutsPending, "timeouts");
            requestTimeoutMillis = timeoutMillis(duration, "requestTimeout");
            return self();
        }

        public B followRedirects(boolean value) {
            followRedirects = value;
            return self();
        }

        public SslOptions<B> ssl() {
            return startSsl(SslOptions<B>::new);
        }

        protected final <S extends SslOptions<B>> S startSsl(BiFunction<String, String, S> factory) {
            requireComplete(sslPending, "ssl");
            sslPending = true;
            return factory.apply(trustStore, trustStorePassword).withParentBuilder(self(), value -> {
                trustStore = value.trustStore;
                trustStorePassword = value.trustStorePassword;
                sslPending = false;
            });
        }

        public TimeoutOptions<B> timeouts() {
            return startTimeouts(TimeoutOptions<B>::new);
        }

        protected final <T extends TimeoutOptions<B>> T startTimeouts(BiFunction<Integer, Long, T> factory) {
            requireComplete(timeoutsPending, "timeouts");
            timeoutsPending = true;
            return factory.apply(connectTimeoutMillis, requestTimeoutMillis).withParentBuilder(self(), value -> {
                connectTimeoutMillis = value.connectTimeoutMillis;
                requestTimeoutMillis = value.requestTimeoutMillis;
                timeoutsPending = false;
            });
        }

        public HeaderBuilder<B> headers() {
            requireComplete(headersPending, "headers");
            headersPending = true;
            return new HeaderBuilder<B>(headers).withParentBuilder(self(), value -> {
                headers = value;
                headersPending = false;
            });
        }

        public B authentication(Authentication authentication) {
            requireComplete(authPending, "auth");
            this.authentication = authentication;
            return self();
        }

        public Auth.Builder<B> auth(Auth type) {
            requireComplete(authPending, "auth");
            Auth.Builder<B> builder = new Auth.Builder<>(type);
            authPending = true;
            return builder.withParentBuilder(self(), value -> {
                authentication = value;
                authPending = false;
            });
        }
    }

    public static class Builder extends OptionsBuilder<Builder, Http> {
        @Override
        protected Builder self() { return this; }

        @Override
        public Http build() { return buildHttp(); }

        @Override
        public Builder userAgent(String value) { return super.userAgent(value); }
        @Override
        public Builder contentType(String value) { return super.contentType(value); }
        @Override
        public Builder trustStore(String path) { return super.trustStore(path); }
        @Override
        public Builder trustStorePassword(String password) { return super.trustStorePassword(password); }
        @Override
        public Builder connectTimeout(Duration duration) { return super.connectTimeout(duration); }
        @Override
        public Builder requestTimeout(Duration duration) { return super.requestTimeout(duration); }
        @Override
        public Builder followRedirects(boolean value) { return super.followRedirects(value); }
        @Override
        public Builder authentication(Authentication authentication) { return super.authentication(authentication); }
        @Override
        public SslBuilder ssl() { return startSsl(SslBuilder::new); }
        @Override
        public TimeoutsBuilder timeouts() { return startTimeouts(TimeoutsBuilder::new); }
    }

    public static class SslOptions<P> extends NestedBuilder<P, SslOptions<P>> {
        private String trustStore;
        private String trustStorePassword;
        private boolean completed;

        private SslOptions(String trustStore, String trustStorePassword) {
            this.trustStore = trustStore;
            this.trustStorePassword = trustStorePassword;
        }

        public SslOptions<P> trustStore(String path) {
            validateTrustStore(path);
            trustStore = path;
            return this;
        }

        public SslOptions<P> trustStorePassword(String password) {
            validateTrustStorePassword(password);
            trustStorePassword = password;
            return this;
        }

        @Override
        public SslOptions<P> build() {
            return this;
        }

        @Override
        public P done() {
            if (completed) {
                throw new IllegalStateException("SSL builder is already complete");
            }
            P parent = super.done();
            completed = true;
            return parent;
        }
    }

    public static class SslBuilder extends SslOptions<Builder> {
        private SslBuilder(String trustStore, String trustStorePassword) {
            super(trustStore, trustStorePassword);
        }

        @Override
        public SslBuilder trustStore(String path) { super.trustStore(path); return this; }
        @Override
        public SslBuilder trustStorePassword(String password) { super.trustStorePassword(password); return this; }
        @Override
        public SslBuilder build() { return this; }
        @Override
        public Builder done() { return super.done(); }
    }

    public static class TimeoutOptions<P> extends NestedBuilder<P, TimeoutOptions<P>> {
        private int connectTimeoutMillis;
        private long requestTimeoutMillis;
        private boolean completed;

        private TimeoutOptions(int connectTimeoutMillis, long requestTimeoutMillis) {
            this.connectTimeoutMillis = connectTimeoutMillis;
            this.requestTimeoutMillis = requestTimeoutMillis;
        }

        public TimeoutOptions<P> connect(Duration duration) {
            connectTimeoutMillis = timeoutMillis(duration, "connectTimeout");
            return this;
        }

        public TimeoutOptions<P> request(Duration duration) {
            requestTimeoutMillis = timeoutMillis(duration, "requestTimeout");
            return this;
        }

        @Override
        public TimeoutOptions<P> build() {
            return this;
        }

        @Override
        public P done() {
            if (completed) {
                throw new IllegalStateException("Timeouts builder is already complete");
            }
            P parent = super.done();
            completed = true;
            return parent;
        }
    }

    public static class TimeoutsBuilder extends TimeoutOptions<Builder> {
        private TimeoutsBuilder(int connectTimeoutMillis, long requestTimeoutMillis) {
            super(connectTimeoutMillis, requestTimeoutMillis);
        }

        @Override
        public TimeoutsBuilder connect(Duration duration) { super.connect(duration); return this; }
        @Override
        public TimeoutsBuilder request(Duration duration) { super.request(duration); return this; }
        @Override
        public TimeoutsBuilder build() { return this; }
        @Override
        public Builder done() { return super.done(); }
    }

    public static class HeaderBuilder<P> extends NestedBuilder<P, Map<String, String>> {
        private final Map<String, String> values;

        private HeaderBuilder(Map<String, String> initial) {
            values = newHeaders();
            values.putAll(initial);
        }

        public HeaderBuilder<P> header(String name, String value) {
            validateHeader(name, value);
            values.put(name, value);
            return this;
        }

        @Override
        public Map<String, String> build() {
            return immutableHeaders(values);
        }
    }

    public static class QueryBuilder<P> extends NestedBuilder<P, List<QueryParameter>> {
        private final List<QueryParameter> values;

        private QueryBuilder(List<QueryParameter> initial) {
            values = new ArrayList<>(initial);
        }

        public QueryBuilder<P> param(String name, String value) {
            if (name == null || name.isEmpty() || value == null) {
                throw new IllegalArgumentException("Query parameter name and value are required");
            }
            values.add(new QueryParameter(name, value));
            return this;
        }

        @Override
        public List<QueryParameter> build() {
            return Collections.unmodifiableList(new ArrayList<>(values));
        }
    }

    private static class QueryParameter {
        private final String name;
        private final String value;

        private QueryParameter(String name, String value) {
            this.name = name;
            this.value = value;
        }
    }

    public Request request() {
        return new Request();
    }

    public class Request {
        private String url;
        private Map<String, String> headers = newHeaders();
        private List<QueryParameter> query = Collections.emptyList();
        private byte[] body;
        private boolean headersPending;
        private boolean queryPending;

        public Request url(String url) {
            if (url == null || url.isBlank()) {
                throw new IllegalArgumentException("url is required");
            }
            this.url = url;
            return this;
        }

        public HeaderBuilder<Request> headers() {
            requireComplete(headersPending, "headers");
            headersPending = true;
            return new HeaderBuilder<Request>(headers).withParentBuilder(this, value -> {
                headers = value;
                headersPending = false;
            });
        }

        public QueryBuilder<Request> query() {
            requireComplete(queryPending, "query");
            queryPending = true;
            return new QueryBuilder<Request>(query).withParentBuilder(this, value -> {
                query = value;
                queryPending = false;
            });
        }

        public Request body(String body) {
            if (body == null) {
                throw new IllegalArgumentException("body is required");
            }
            this.body = body.getBytes(StandardCharsets.UTF_8);
            return this;
        }

        public Request body(byte[] body) {
            if (body == null) {
                throw new IllegalArgumentException("body is required");
            }
            this.body = body.clone();
            return this;
        }

        public Response get() throws Exception { return send("GET"); }
        public Response post() throws Exception { return send("POST"); }
        public Response put() throws Exception { return send("PUT"); }
        public Response patch() throws Exception { return send("PATCH"); }
        public Response delete() throws Exception { return send("DELETE"); }

        private Response send(String method) throws Exception {
            requireComplete(headersPending, "headers");
            requireComplete(queryPending, "query");
            if (url == null) {
                throw new IllegalStateException("url is required");
            }
            URI uri;
            try {
                URIBuilder builder = new URIBuilder(url);
                for (QueryParameter parameter : query) {
                    builder.addParameter(parameter.name, parameter.value);
                }
                uri = builder.build();
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException("Invalid request URL", e);
            }
            if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || uri.getHost() == null) {
                throw new IllegalArgumentException("Request URL must be an HTTP or HTTPS URL");
            }
            HttpRequestBase request;
            switch (method) {
                case "GET": request = new HttpGet(uri); break;
                case "POST": request = new HttpPost(uri); break;
                case "PUT": request = new HttpPut(uri); break;
                case "PATCH": request = new HttpPatch(uri); break;
                case "DELETE": request = new HttpDelete(uri); break;
                default: throw new IllegalStateException("Unsupported HTTP method");
            }
            if (body != null) {
                if (!(request instanceof HttpEntityEnclosingRequestBase)) {
                    throw new IllegalStateException(method + " does not support a request body");
                }
                ((HttpEntityEnclosingRequestBase) request).setEntity(new ByteArrayEntity(body.clone()));
            }
            return execute(request, headers);
        }
    }

    public static class Response {
        private final int statusCode;
        private final Map<String, List<String>> headers;
        private final byte[] body;
        private final String contentType;

        private Response(int statusCode, Header[] responseHeaders, byte[] body, String contentType) {
            this.statusCode = statusCode;
            Map<String, List<String>> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            for (Header header : responseHeaders) {
                values.computeIfAbsent(header.getName(), key -> new ArrayList<>()).add(header.getValue());
            }
            values.replaceAll((key, value) -> Collections.unmodifiableList(value));
            this.headers = Collections.unmodifiableMap(values);
            this.body = body;
            this.contentType = contentType;
        }

        public int getStatusCode() { return statusCode; }
        public Map<String, List<String>> getHeaders() { return headers; }
        public String getBody() {
            ContentType type = contentType == null ? null : ContentType.parse(contentType);
            return new String(body, type == null || type.getCharset() == null
                ? StandardCharsets.UTF_8 : type.getCharset());
        }
        public byte[] getBytes() { return body.clone(); }
    }

    public static class ResponseException extends IOException {
        private static final long serialVersionUID = 1L;
        private final Response response;

        private ResponseException(Response response) {
            super(errorMessage(response));
            this.response = response;
        }

        public Response getResponse() { return response; }

        private static String errorMessage(Response response) {
            String message = "HTTP request failed with status " + response.getStatusCode();
            try {
                String body = response.getBody();
                return body.isEmpty() ? message : message + ": " + body;
            } catch (org.apache.http.ParseException | IllegalArgumentException e) {
                return message + " (response body could not be decoded; see getResponse().getBytes())";
            }
        }
    }

    public String get(String url) throws Exception {
        return legacyString(request().url(url).get());
    }

    public byte[] getBytes(String url) throws Exception {
        return request().url(url).get().getBytes();
    }

    public String post(String url, String data) throws Exception {
        return legacyString(request().url(url).body(data).post());
    }

    public String put(String url, String data) throws Exception {
        return legacyString(request().url(url).body(data).put());
    }

    private Response execute(HttpRequestBase request, Map<String, String> requestHeaders) throws Exception {
        Map<String, String> combined = newHeaders();
        combined.put("User-Agent", userAgent);
        combined.put("Content-Type", contentType);
        combined.putAll(headers);
        combined.putAll(requestHeaders);
        Authentication currentAuthentication = authentication;
        if (currentAuthentication != null && combined.containsKey("Authorization")) {
            throw new IllegalStateException("Authorization header conflicts with configured authentication");
        }
        if (combined.containsKey("Authorization")) {
            requireHttps(request, "Authorization header");
        }
        combined.forEach(request::setHeader);
        HttpClientBuilder client = HttpClientBuilder.create();
        if (sslContext != null) {
            client.setSSLContext(sslContext);
        }
        if (connectTimeoutMillis != 0) {
            client.setDefaultRequestConfig(RequestConfig.custom()
                .setConnectTimeout(connectTimeoutMillis)
                .setConnectionRequestTimeout(connectTimeoutMillis).build());
        }
        boolean hasCustomHeaders = !headers.isEmpty() || !requestHeaders.isEmpty();
        if (Boolean.TRUE.equals(followRedirects) && (currentAuthentication != null || hasCustomHeaders)) {
            throw new IllegalStateException("Redirects cannot be enabled with authentication or custom headers");
        }
        if (Boolean.FALSE.equals(followRedirects) || currentAuthentication != null || hasCustomHeaders) {
            client.disableRedirectHandling();
        }
        if (currentAuthentication != null) {
            currentAuthentication.configure(client, request);
        }
        AtomicBoolean timedOut = new AtomicBoolean();
        ScheduledFuture<?> timeout = requestTimeoutMillis == 0 ? null : TIMEOUTS.schedule(() -> {
            timedOut.set(true);
            request.abort();
        }, requestTimeoutMillis, TimeUnit.MILLISECONDS);
        try (CloseableHttpClient http = client.build();
             CloseableHttpResponse response = http.execute(request)) {
            int status = response.getStatusLine().getStatusCode();
            HttpEntity entity = response.getEntity();
            byte[] bytes = entity == null ? new byte[0] : EntityUtils.toByteArray(entity);
            if (timedOut.get()) {
                throw new SocketTimeoutException("HTTP request timed out");
            }
            Header contentTypeHeader = response.getFirstHeader("Content-Type");
            Response result = new Response(status, response.getAllHeaders(), bytes,
                contentTypeHeader == null ? null : contentTypeHeader.getValue());
            if (status < 200 || status >= 300) {
                throw new ResponseException(result);
            }
            return result;
        } catch (IOException e) {
            if (timedOut.get() && !(e instanceof SocketTimeoutException)) {
                SocketTimeoutException timeoutException = new SocketTimeoutException("HTTP request timed out");
                timeoutException.initCause(e);
                throw timeoutException;
            }
            throw e;
        } finally {
            if (timeout != null) {
                timeout.cancel(false);
            }
        }
    }

    private static String legacyString(Response response) throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new ByteArrayInputStream(response.body)))) {
            StringBuilder result = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                result.append(line);
            }
            return result.toString();
        }
    }

    private static void requireHttps(HttpRequestBase request, String name) {
        if (!"https".equalsIgnoreCase(request.getURI().getScheme())) {
            throw new IllegalArgumentException(name + " requires HTTPS");
        }
    }

    private static void requireComplete(boolean pending, String name) {
        if (pending) {
            throw new IllegalStateException("Complete the " + name + " builder with done()");
        }
    }

    private static void validateTrustStore(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("trustStore is required");
        }
    }

    private static void validateTrustStorePassword(String password) {
        if (password == null) {
            throw new IllegalArgumentException("trustStorePassword is required");
        }
    }

    private static int timeoutMillis(Duration duration, String name) {
        if (duration == null || duration.isNegative() || duration.isZero()
                || duration.compareTo(Duration.ofMillis(Integer.MAX_VALUE)) > 0
                || duration.compareTo(Duration.ofMillis(1)) < 0) {
            throw new IllegalArgumentException(name + " must be between 1 ms and " + Integer.MAX_VALUE + " ms");
        }
        return (int) duration.toMillis();
    }

    private static Map<String, String> newHeaders() {
        return new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    }

    private static Map<String, String> immutableHeaders(Map<String, String> values) {
        Map<String, String> copy = newHeaders();
        copy.putAll(values);
        return Collections.unmodifiableMap(copy);
    }

    private static void validateHeader(String name, String value) {
        if (name == null || !name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) {
            throw new IllegalArgumentException("Invalid header name");
        }
        if (value == null || value.chars().anyMatch(c -> (c < 32 && c != '\t') || c == 127)) {
            throw new IllegalArgumentException("Invalid header value");
        }
    }

    private static ScheduledThreadPoolExecutor createTimeoutExecutor() {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, runnable -> {
            Thread thread = new Thread(runnable, "http-request-timeouts");
            thread.setDaemon(true);
            return thread;
        });
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    public String debug() {
        return "userAgent | " + userAgent + "\n"
            + "contentType | " + contentType + "\n"
            + "headers | " + (headers.isEmpty() ? "{}" : "[redacted]") + "\n"
            + "authentication | " + (authentication == null ? "null" : "[redacted]") + "\n";
    }
}
