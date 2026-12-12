# HTTP client

## Building

The `nestedbuilder` dependency is hosted on GitHub Packages. Downloads require
authentication, even though the package is public.

Create a GitHub **personal access token (classic)** with `read:packages` and
an appropriate expiration. Keep the token out of source control and chat.
Set the `GITHUB_PACKAGES_TOKEN` environment variable in your build environment,
and add the following server to your user Maven settings (`~/.m2/settings.xml`):

```xml
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0">
  <servers>
    <server>
      <id>github-java-libraries</id>
      <username>jeremybcook</username>
      <password>${env.GITHUB_PACKAGES_TOKEN}</password>
    </server>
  </servers>
</settings>
```

If you already have Maven settings, add the `server` entry to the existing
`servers` element instead of replacing the file. The server ID must match the
repository ID in the POM. An environment variable avoids committing the token;
its storage and visibility depend on how your system sets it.

With Maven 3.10 or later, consider adding `repositoryOrigins` to the server
entry to restrict those credentials to `https://maven.pkg.github.com`; see
the [Maven settings reference](https://maven.apache.org/settings.html#Server_Repository_Origins).

From the `client-http` directory, run:

```shell
mvn verify
```

Maven may use a previously cached copy of the package. Other projects that
consume `client-http` also need access to GitHub Packages to resolve its
transitive `nestedbuilder` dependency.

## Automated builds and releases

GitHub Actions builds and tests on Java 21 and 25 for pushes to `main` and
pull requests targeting `main`. It authenticates to GitHub Packages with the
workflow's `GITHUB_TOKEN` to download `nestedbuilder`; cross-repository access
must be available to that token.

To publish a release, set a new three-part numeric version in the POM and push
it to `main`. After both checks pass, Actions publishes to GitHub Packages and
creates a tag such as `client-http-v0.1.0`. Pull requests do not publish.
Existing tagged packages are not overwritten. If a package or tag is missing
or incomplete after a failed release, inspect both before resolving the
inconsistency and rerunning the job.

If publication succeeded but tagging failed, verify the published artifacts
and release commit before creating the missing tag for that exact commit.

## Configuration

Configure client-wide defaults and authentication using nested builders:

```java
import java.time.Duration;
import io.github.jeremybcook.client.Auth;
import io.github.jeremybcook.client.Http;

Http http = new Http.Builder()
    .userAgent("MyApplication/1.0")
    .contentType("application/json; charset=utf-8")
    .timeouts()
        .connect(Duration.ofSeconds(10))
        .request(Duration.ofSeconds(30))
        .done()
    .followRedirects(false)
    .ssl()
        .trustStore(trustStorePath)
        .trustStorePassword(trustStorePassword)
        .done()
    .headers()
        .header("X-Application", "MyApplication")
        .header("X-Version", "1")
        .done()
    .auth(Auth.BEARER_TOKEN)
        .token(accessToken)
        .done()
    .build();
```

All settings are optional; use a trust store only when needed. A configured
trust store applies to this client, not to the JVM's global SSL properties.
Timeouts are positive durations of at least one millisecond. `connect`
limits connection establishment, and `request` aborts the request when
its deadline elapses, including while reading the response. DNS resolution is
performed by the underlying Java networking stack and may not be interruptible.
Without an explicit timeout, the underlying client defaults apply.
The existing top-level `connectTimeout`, `requestTimeout`, `trustStore`, and
`trustStorePassword` methods remain available.

## Requests

```java
Http.Response response = http.request()
    .url("https://example.com/items?sort=date")
    .query()
        .param("startDate", "2026-10-01")
        .param("endDate", "2026-10-31")
        .done()
    .headers()
        .header("X-Request-Id", requestId)
        .done()
    .get();

int status = response.getStatusCode();
String text = response.getBody();
byte[] bytes = response.getBytes();
```

Query names and values are UTF-8 encoded; repeated names are supported.
`response.getHeaders()` provides case-insensitive names with a list of values.
Text responses use their declared charset, or UTF-8 if none is declared.
Binary responses are returned unchanged by `getBytes()`.

```java
Http.Response created = http.request()
    .url("https://example.com/items")
    .headers().header("Content-Type", "application/json").done()
    .body(json)
    .post();
```

`body(...)` accepts a UTF-8 string or a byte array. `post()`, `put()`, and
`patch()` support bodies; `get()` and `delete()` reject them. An omitted body
is sent as an empty request. Non-2xx responses throw an `IOException` with the
status code and server response body in the message. Specifically, they throw
`Http.ResponseException`, whose `getResponse()` provides the status, headers,
text and raw bytes. If the declared content type cannot be decoded, the
exception retains the status and raw bytes instead. Server responses may
contain sensitive information, so take care when logging them. Existing
`get(url)`, `getBytes(url)`, `post(url, data)`, and
`put(url, data)` methods remain available; the text convenience methods retain
their original behavior of removing line breaks from the response.

Header names are case-insensitive, and request headers replace same-named
client defaults for that request only. Header names and values are validated
to prevent header injection. Use HTTPS for sensitive headers, and never put
credentials in source code.

## Authentication and redirects

Requests use no authentication by default. Bearer and Basic authentication
require HTTPS. `Auth.NONE` explicitly selects no authentication. Every nested
builder requires `.done()`. `Auth.WINDOWS` remains unimplemented.
`http.setAuthentication(...)` replaces authentication for subsequent requests;
passing `null` disables it.

An explicit `Authorization` header is permitted only over HTTPS and conflicts
with configured authentication. Authenticated requests and requests with
custom headers do not follow redirects, to avoid forwarding credentials or
other potentially sensitive headers. Explicitly enabling redirects with
authentication or custom headers fails rather than weakening that protection.
Without either, redirects retain the underlying client's default behavior
unless configured with `followRedirects(...)`.

`Http.Authentication` also allows custom implementations to configure both the
HTTP client and request.
