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
package com.gatf.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.selenium.ErrorType;
import com.gatf.selenium.SeleniumTest.FailSubTestException;
import com.gatf.selenium.SeleniumTest.GatfRunTimeError;
import com.gatf.selenium.SeleniumTest.GatfRunTimeErrors;

/** Δ244b (D2): the playTest error JSON carries errorType beside error, and in each tuple (index 4). */
class Delta244bUiTest {

    static com.gatf.ui.http.GatfResponse response(java.io.StringWriter body, int[] status) {
        return (com.gatf.ui.http.GatfResponse) java.lang.reflect.Proxy.newProxyInstance(Delta244bUiTest.class.getClassLoader(),
                new Class<?>[] { com.gatf.ui.http.GatfResponse.class }, (p, m, a) -> {
                    if (m.getName().equals("getWriter")) return body;
                    if (m.getName().equals("setStatus") && a[0] instanceof Integer) status[0] = (Integer) a[0];
                    if (m.isDefault()) return java.lang.reflect.InvocationHandler.invokeDefault(p, m, a);
                    return m.getReturnType() == boolean.class ? Boolean.FALSE : m.getReturnType() == int.class ? 0 : null;
                });
    }

    /** A failure as pushResult leaves it: the tuple from {@link ErrorType#details}. */
    static GatfRunTimeError failure(Throwable cause, int line) throws Exception {
        FailSubTestException e = new FailSubTestException(String.valueOf(cause.getMessage()));
        java.lang.reflect.Field f = GatfRunTimeError.class.getDeclaredField("details");
        f.setAccessible(true);
        f.set(e, ErrorType.details("<<< int x = Integer.parseInt(v); >>>", line, "tests/vitals.sel", cause));
        return e;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> json(Throwable e) throws Exception {
        java.io.StringWriter body = new java.io.StringWriter();
        java.io.PrintStream err = System.err;
        System.setErr(new java.io.PrintStream(new java.io.ByteArrayOutputStream(), true, "UTF-8"));
        try {
            GatfConfigToolUtil.handleError(e, response(body, new int[1]), null);
        } finally {
            System.setErr(err);
        }
        return new ObjectMapper().readValue(body.toString(), Map.class);
    }

    @Test
    void playTestErrorJsonHasTheTypeBesideTheErrorAndInTheTuple() throws Exception {
        Map<String, Object> one = json(failure(new NumberFormatException("empty String"), 1114));
        assertThat(one.get("errorType")).isEqualTo("NumberFormatException");
        assertThat((List<Object>) one.get("error")).containsExactly("<<< int x = Integer.parseInt(v); >>>", 1114, "tests/vitals.sel",
                "NumberFormatException: empty String", "NumberFormatException");

        Map<String, Object> many = json(new GatfRunTimeErrors(List.of(failure(new NumberFormatException("empty String"), 1114),
                failure(new com.gatf.GatfAssert.GatfAssertionError("Element not found by selector id@'x' at line number 9 "), 9))));
        assertThat(many.get("errorType")).isEqualTo("NumberFormatException");
        List<List<Object>> others = (List<List<Object>>) many.get("others");
        assertThat(others).hasSize(1);
        assertThat(others.get(0).get(3)).isEqualTo("Element not found by selector id@'x' at line number 9 ");
        assertThat(others.get(0).get(4)).isNull();
    }
}
