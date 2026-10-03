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
package com.gatf.db;

import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Δ200: AWS Signature Version 4 for one request, JDK only (no AWS SDK). Pure: the clock and the credentials are
 * arguments, so the AWS test-suite vectors run as unit tests.
 *
 * <p>{@link #sign} returns the headers to add ({@code X-Amz-Date}, {@code Authorization}, and
 * {@code X-Amz-Security-Token} when a session token is set). The signature covers {@code host}, every header passed
 * in, the date and the token. The secret key never appears in the output.
 */
public final class SigV4 {

    static final DateTimeFormatter AMZ_DATE = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private SigV4() {
    }

    /**
     * @param headers headers that will be sent and should be signed (not {@code host}; it comes from the URI)
     * @return the headers to add to the request
     */
    public static Map<String, String> sign(String method, URI uri, Map<String, String> headers, byte[] body,
            String accessKey, String secretKey, String sessionToken, String region, String service, Instant now) {
        String amzDate = AMZ_DATE.format(now);
        String date = amzDate.substring(0, 8);
        TreeMap<String, String> canon = new TreeMap<>();
        canon.put("host", host(uri));
        for (Map.Entry<String, String> e : headers.entrySet()) {
            canon.put(e.getKey().toLowerCase(Locale.ROOT), trimAll(e.getValue()));
        }
        canon.put("x-amz-date", amzDate);
        if (sessionToken != null) canon.put("x-amz-security-token", sessionToken);
        StringBuilder ch = new StringBuilder();
        for (Map.Entry<String, String> e : canon.entrySet()) ch.append(e.getKey()).append(':').append(e.getValue()).append('\n');
        String signed = String.join(";", canon.keySet());
        String canonical = method + "\n" + path(uri) + "\n" + query(uri) + "\n" + ch + "\n" + signed + "\n" + hex(sha256(body));
        String scope = date + "/" + region + "/" + service + "/aws4_request";
        String toSign = "AWS4-HMAC-SHA256\n" + amzDate + "\n" + scope + "\n" + hex(sha256(canonical.getBytes(StandardCharsets.UTF_8)));
        byte[] k = hmac(("AWS4" + secretKey).getBytes(StandardCharsets.UTF_8), date);
        k = hmac(k, region);
        k = hmac(k, service);
        k = hmac(k, "aws4_request");
        String sig = hex(hmac(k, toSign));
        Map<String, String> out = new TreeMap<>();
        out.put("X-Amz-Date", amzDate);
        if (sessionToken != null) out.put("X-Amz-Security-Token", sessionToken);
        out.put("Authorization", "AWS4-HMAC-SHA256 Credential=" + accessKey + "/" + scope + ", SignedHeaders=" + signed
                + ", Signature=" + sig);
        return out;
    }

    /** The Host header value: host, plus the port when it isn't the scheme's default. */
    static String host(URI uri) {
        int port = uri.getPort();
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        boolean dflt = port == -1 || port == 80 && scheme.equals("http") || port == 443 && scheme.equals("https");
        return uri.getHost().toLowerCase(Locale.ROOT) + (dflt ? "" : ":" + port);
    }

    private static String trimAll(String v) {
        return v == null ? "" : v.trim().replaceAll("\\s+", " ");
    }

    /**
     * The canonical path: each segment of the (already encoded) raw path is URI-encoded again, the double encoding
     * AWS specifies for every service but S3; "/" when empty. DynamoDB always signs "/".
     */
    static String path(URI uri) {
        String raw = uri.getRawPath();
        if (raw == null || raw.isEmpty()) return "/";
        StringBuilder b = new StringBuilder();
        String[] segs = raw.split("/", -1);
        for (int i = 0; i < segs.length; i++) {
            if (i > 0) b.append('/');
            b.append(encode(segs[i]));
        }
        return b.toString();
    }

    /** Sorted, encoded query parameters. */
    static String query(URI uri) {
        String raw = uri.getRawQuery();
        if (raw == null || raw.isEmpty()) return "";
        List<String[]> kv = new ArrayList<>();
        for (String p : raw.split("&")) {
            if (p.isEmpty()) continue;
            int eq = p.indexOf('=');
            String k = URLDecoder.decode((eq < 0 ? p : p.substring(0, eq)).replace("+", "%2B"), StandardCharsets.UTF_8);
            String v = eq < 0 ? "" : URLDecoder.decode(p.substring(eq + 1).replace("+", "%2B"), StandardCharsets.UTF_8);
            kv.add(new String[] {encode(k), encode(v)});
        }
        kv.sort((a, b) -> a[0].equals(b[0]) ? a[1].compareTo(b[1]) : a[0].compareTo(b[0]));
        StringBuilder b = new StringBuilder();
        for (String[] e : kv) {
            if (b.length() > 0) b.append('&');
            b.append(e[0]).append('=').append(e[1]);
        }
        return b.toString();
    }

    /** RFC 3986 encoding: unreserved characters stay, everything else is %XX (upper case). */
    static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
    }

    static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data == null ? new byte[0] : data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] hmac(byte[] key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
        return s.toString();
    }
}
