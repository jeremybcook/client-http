package io.github.jeremybcook.client;

import io.github.jeremybcook.nestedbuilder.NestedBuilder;

public enum Auth {
    BEARER_TOKEN,
    BASIC_AUTH,
    WINDOWS,
    NONE;

    public static class Builder<P> extends NestedBuilder<P, Http.Authentication> {
        private final Auth type;
        private String token;
        private String username;
        private String password;

        public Builder(Auth type) {
            if (type == null) {
                throw new IllegalArgumentException("Authentication type is required");
            }
            this.type = type;
        }

        public Builder<P> token(String token) {
            this.token = token;
            return this;
        }

        public Builder<P> username(String username) {
            this.username = username;
            return this;
        }

        public Builder<P> password(String password) {
            this.password = password;
            return this;
        }

        @Override
        public Http.Authentication build() {
            switch (type) {
                case BEARER_TOKEN:
                    if (username != null || password != null) {
                        throw new IllegalArgumentException("Bearer authentication does not use a username or password");
                    }
                    return Http.Authentication.bearer(token);
                case BASIC_AUTH:
                    if (token != null) {
                        throw new IllegalArgumentException("Basic authentication does not use a token");
                    }
                    return Http.Authentication.basic(username, password);
                case NONE:
                    if (token != null || username != null || password != null) {
                        throw new IllegalArgumentException("No-auth configuration cannot contain credentials");
                    }
                    return null;
                case WINDOWS:
                    throw new UnsupportedOperationException("Windows authentication is not implemented");
                default:
                    throw new IllegalStateException("Unsupported authentication type");
            }
        }
    }
}
