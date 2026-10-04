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

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Δ200 R1: AWS Signature V4 against the published AWS test-suite vectors. */
public class SigV4Test {

    static final String AK = "AKIDEXAMPLE";
    static final String SK = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY";
    static final Instant T = Instant.parse("2015-08-30T12:36:00Z");

    @Test
    void getVanilla() {
        Map<String, String> h = SigV4.sign("GET", URI.create("https://example.amazonaws.com/"), new LinkedHashMap<>(), new byte[0],
                AK, SK, null, "us-east-1", "service", T);
        assertThat(h).containsEntry("X-Amz-Date", "20150830T123600Z");
        assertThat(h.get("Authorization")).isEqualTo("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/service/aws4_request, "
                + "SignedHeaders=host;x-amz-date, Signature=5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31");
    }

    @Test
    void postVanilla() {
        Map<String, String> h = SigV4.sign("POST", URI.create("https://example.amazonaws.com"), new LinkedHashMap<>(), null,
                AK, SK, null, "us-east-1", "service", T);
        assertThat(h.get("Authorization")).endsWith("Signature=5da7c1a2acd57cee7505fc6676e4e544621c30862966e37dddb68e92efbe5d6b");
    }

    @Test
    void iamListUsersWithQueryAndContentType() {
        Map<String, String> in = new LinkedHashMap<>();
        in.put("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
        Map<String, String> h = SigV4.sign("GET", URI.create("https://iam.amazonaws.com/?Version=2010-05-08&Action=ListUsers"), in,
                new byte[0], AK, SK, null, "us-east-1", "iam", T);
        assertThat(h.get("Authorization")).isEqualTo("AWS4-HMAC-SHA256 Credential=AKIDEXAMPLE/20150830/us-east-1/iam/aws4_request, "
                + "SignedHeaders=content-type;host;x-amz-date, Signature=5d672d79c15b13162d9279b0855cfba6789a8edb4c82c400e06b5924a6f2b5d7");
    }

    @Test
    void sessionTokenIsSignedAndTheSecretNeverAppears() {
        Map<String, String> h = SigV4.sign("POST", URI.create("http://localhost:8000/"), Map.of("X-Amz-Target", "DynamoDB_20120810.Query"),
                "{}".getBytes(), AK, SK, "tok-123456", "eu-west-1", "dynamodb", T);
        assertThat(h).containsEntry("X-Amz-Security-Token", "tok-123456");
        assertThat(h.get("Authorization")).contains("SignedHeaders=host;x-amz-date;x-amz-security-token;x-amz-target");
        assertThat(h.toString()).doesNotContain(SK);
        assertThat(SigV4.host(URI.create("http://localhost:8000/"))).isEqualTo("localhost:8000");
        assertThat(SigV4.host(URI.create("https://Dynamodb.us-east-1.amazonaws.com:443/"))).isEqualTo("dynamodb.us-east-1.amazonaws.com");
        assertThat(SigV4.encode("a b*~")).isEqualTo("a%20b%2A~");
    }

    @Test
    void nonS3PathsAreDoubleEncoded() {
        assertThat(SigV4.path(java.net.URI.create("https://h/a%20b/c"))).isEqualTo("/a%2520b/c");
        assertThat(SigV4.path(java.net.URI.create("https://h"))).isEqualTo("/");
    }
}
