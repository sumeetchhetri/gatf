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
package com.gatf.schedule;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Δ197: verifies a signed webhook call. Pure (no HTTP types): headers come in as a lookup function, time as a number.
 *
 * <p><b>GATF scheme</b> (always on): {@code X-Gatf-Timestamp: <unix seconds>} and
 * {@code X-Gatf-Signature: sha256=<hex HMAC-SHA256(secret, timestamp + "." + body)>}. The timestamp must be within
 * {@link #WINDOW_SECONDS} of now, and an identical signature is refused a second time inside that window (replay).
 *
 * <p><b>GitHub scheme</b> (opt-in per webhook): {@code X-Hub-Signature-256: sha256=<hex HMAC-SHA256(secret, body)>};
 * GitHub sends no timestamp, so a call is refused when its {@code X-GitHub-Delivery} id (required) or its signed body was
 * seen in the last 24 hours. A captured call older than that can be replayed: use the GATF scheme where that matters.
 *
 * <p>Signatures are compared in constant time ({@link MessageDigest#isEqual}). The {@code /trigger} route already goes
 * through Δ188's shared guard ({@code UiGuard.guardAll} gives it the Host rule, Δ197a); its authentication stays here,
 * because {@code UiGuard.guardWebhook} checks a bare body HMAC with no timestamp, replay window or GitHub scheme
 * (Δ240b: the old merge note is resolved).
 */
public final class WebhookVerifier {

    public static final String H_TIMESTAMP = "X-Gatf-Timestamp";
    public static final String H_SIGNATURE = "X-Gatf-Signature";
    public static final String H_GITHUB_SIGNATURE = "X-Hub-Signature-256";
    public static final String H_GITHUB_DELIVERY = "X-GitHub-Delivery";
    public static final long WINDOW_SECONDS = 300;
    /** GitHub signs no timestamp: a delivery id or an identical signed body is refused for this long. */
    public static final long GITHUB_MEMORY_SECONDS = 24 * 3600;
    private static final int REMEMBER = 65536;   // about 10 MB at most; GitHub calls keep two entries for 24 h

    public enum Verdict {
        OK, MISSING_SIGNATURE, BAD_SIGNATURE, STALE_TIMESTAMP, REPLAY
    }

    /** signature or delivery id → epoch second it may be forgotten at. */
    private final Map<String, Long> seen = new LinkedHashMap<>();

    public synchronized Verdict verify(byte[] secret, boolean allowGithub, Function<String, String> header, byte[] body,
            long nowEpochSeconds) {
        expire(nowEpochSeconds);
        String sig = header.apply(H_SIGNATURE);
        String ts = header.apply(H_TIMESTAMP);
        if (sig != null || ts != null) {
            if (sig == null || ts == null) return Verdict.MISSING_SIGNATURE;
            long t;
            try {
                if (ts.length() > 12) return Verdict.STALE_TIMESTAMP;
                t = Long.parseLong(ts.trim());
            } catch (NumberFormatException e) {
                return Verdict.STALE_TIMESTAMP;
            }
            byte[] msg = concat((ts.trim() + ".").getBytes(StandardCharsets.UTF_8), body);
            if (!matches(secret, msg, sig)) return Verdict.BAD_SIGNATURE;
            if (Math.abs(nowEpochSeconds - t) > WINDOW_SECONDS) return Verdict.STALE_TIMESTAMP;
            String key = "g:" + sig.trim().toLowerCase();
            if (seen.containsKey(key)) return Verdict.REPLAY;
            remember(key, nowEpochSeconds + 2 * WINDOW_SECONDS);
            return Verdict.OK;
        }
        String gh = header.apply(H_GITHUB_SIGNATURE);
        if (allowGithub && gh != null) {
            if (!matches(secret, body, gh)) return Verdict.BAD_SIGNATURE;
            String delivery = header.apply(H_GITHUB_DELIVERY);
            if (delivery == null || delivery.trim().isEmpty() || delivery.length() > 128) return Verdict.MISSING_SIGNATURE;
            // the delivery id is not signed, so the signed body is what really identifies a call: remember both
            String key = "h:" + delivery.trim();
            String sigKey = "s:" + gh.trim().toLowerCase();
            if (seen.containsKey(key) || seen.containsKey(sigKey)) return Verdict.REPLAY;
            remember(key, nowEpochSeconds + GITHUB_MEMORY_SECONDS);
            remember(sigKey, nowEpochSeconds + GITHUB_MEMORY_SECONDS);
            return Verdict.OK;
        }
        return Verdict.MISSING_SIGNATURE;
    }

    /** {@code sha256=<hex>} of HMAC-SHA256(secret, timestamp + "." + body): what a caller sends in {@link #H_SIGNATURE}. */
    public static String sign(byte[] secret, String timestamp, byte[] body) {
        return "sha256=" + hex(hmac(secret, concat((timestamp + ".").getBytes(StandardCharsets.UTF_8), body)));
    }

    /** {@code sha256=<hex>} of HMAC-SHA256(secret, body): GitHub's {@link #H_GITHUB_SIGNATURE}. */
    public static String signGithub(byte[] secret, byte[] body) {
        return "sha256=" + hex(hmac(secret, body));
    }

    private static boolean matches(byte[] secret, byte[] msg, String header) {
        String h = header.trim();
        if (!h.regionMatches(true, 0, "sha256=", 0, 7)) return false;
        byte[] given = unhex(h.substring(7));
        if (given == null) return false;
        return MessageDigest.isEqual(hmac(secret, msg), given);
    }

    static byte[] hmac(byte[] secret, byte[] msg) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(msg);
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    private void remember(String key, long until) {
        seen.put(key, until);
        while (seen.size() > REMEMBER) {
            Iterator<String> it = seen.keySet().iterator();
            it.next();
            it.remove();
        }
    }

    private void expire(long now) {
        seen.values().removeIf(until -> until < now);
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
        return s.toString();
    }

    private static byte[] unhex(String s) {
        if (s.length() != 64) return null;
        byte[] r = new byte[32];
        for (int i = 0; i < 32; i++) {
            int hi = Character.digit(s.charAt(2 * i), 16), lo = Character.digit(s.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null;
            r[i] = (byte) ((hi << 4) | lo);
        }
        return r;
    }
}
