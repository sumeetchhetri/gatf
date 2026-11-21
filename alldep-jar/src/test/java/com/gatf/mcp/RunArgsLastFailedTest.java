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
package com.gatf.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Δ235: the MCP run tool's lastFailed argument. */
class RunArgsLastFailedTest {

    static Map<String, Object> args(Object lastFailed) {
        Map<String, Object> a = new LinkedHashMap<String, Object>();
        a.put("lastFailed", lastFailed);
        return a;
    }

    @Test
    void lastFailedMapsToTheCliFlag() {
        assertEquals(Arrays.asList("test", "--last-failed", "--reporter", "junit,json"), RunArgs.build(args(true)));
        assertEquals(Arrays.asList("test", "--last-failed", "--reporter", "junit,json"), RunArgs.build(args("true")));
        assertEquals(Arrays.asList("test", "--last-failed=warned", "--reporter", "junit,json"), RunArgs.build(args("warned")));
        assertEquals(Arrays.asList("test", "--reporter", "junit,json"), RunArgs.build(args(false)));
        assertEquals(Arrays.asList("test", "--reporter", "junit,json"), RunArgs.build(new LinkedHashMap<String, Object>()));
    }

    @Test
    void anythingElseIsAToolError() {
        McpTool.ToolError e = assertThrows(McpTool.ToolError.class, () -> RunArgs.build(args("--grep=x")));
        assertTrue(e.getMessage().contains("lastFailed"));
    }
}
