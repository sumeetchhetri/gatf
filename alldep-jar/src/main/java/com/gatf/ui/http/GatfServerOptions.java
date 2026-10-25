/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.ui.http;

/**
 * Δ220: how the GATF server listens. TLS is opt-in ({@code GATF_UI_TLS_KEYSTORE}); the keystore password is a secret
 * and is never printed ({@link #toString()} masks it).
 */
public final class GatfServerOptions {

    public final String host;
    public final int port;
    /** A PKCS12 or JKS keystore file, or null for plain HTTP. */
    public final String keystorePath;
    final char[] keystorePassword;
    public final String keystoreType;

    private GatfServerOptions(String host, int port, String keystorePath, char[] keystorePassword, String keystoreType) {
        this.host = host;
        this.port = port;
        this.keystorePath = keystorePath;
        this.keystorePassword = keystorePassword;
        this.keystoreType = keystoreType;
    }

    public static GatfServerOptions of(String host, int port) {
        return new GatfServerOptions(host, port, null, null, null);
    }

    /** These options with TLS from {@code keystorePath} ({@code type} null: guessed from the file name). */
    public GatfServerOptions withTls(String keystorePath, char[] password, String type) {
        if (keystorePath == null || keystorePath.trim().isEmpty()) return this;
        String t = type;
        if (t == null || t.trim().isEmpty()) {
            t = keystorePath.toLowerCase(java.util.Locale.ROOT).endsWith(".jks") ? "JKS" : "PKCS12";
        }
        return new GatfServerOptions(host, port, keystorePath.trim(), password == null ? new char[0] : password.clone(), t);
    }

    public boolean tls() {
        return keystorePath != null;
    }

    /** For the adapter only. */
    public char[] keystorePassword() {
        return keystorePassword == null ? null : keystorePassword.clone();
    }

    @Override
    public String toString() {
        return (tls() ? "https://" : "http://") + host + ":" + port + (tls() ? " (keystore " + keystorePath + ", password ****)" : "");
    }
}
