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
package com.gatf.executor.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

/**
 * Δ187: every value function of {@link GatfFunctionHandler} (random providers, {@code #fn} workflow
 * captures). Regression for the Δ187 fix: the bare forms ({@code number}, {@code alpha},
 * {@code alphanum}, {@code +number}, {@code -number}, {@code decimal}) threw an NPE because the
 * handler tested {@code groupCount()==1}, which is always true for these patterns.
 */
class GatfFunctionHandlerTest {

    @RepeatedTest(5)
    void bareFormsReturnValuesInsteadOfThrowing() {
        assertThat(GatfFunctionHandler.handleFunction("number")).matches("-?\\d+");
        assertThat(GatfFunctionHandler.handleFunction("+number")).matches("\\d+");
        assertThat(GatfFunctionHandler.handleFunction("-number")).matches("-\\d+|0");
        assertThat(GatfFunctionHandler.handleFunction("alpha")).matches("[A-Za-z]{10}");
        assertThat(GatfFunctionHandler.handleFunction("alphanum")).matches("[A-Za-z0-9]{10}");
        assertThat(Double.parseDouble(GatfFunctionHandler.handleFunction("decimal"))).isBetween(0.0, 1.0);
    }

    @RepeatedTest(5)
    void boundedFormsStayInRange() {
        assertThat(Long.parseLong(GatfFunctionHandler.handleFunction("number(10)"))).isBetween(-9L, 9L);
        assertThat(Long.parseLong(GatfFunctionHandler.handleFunction("+number(10)"))).isBetween(0L, 9L);
        assertThat(Long.parseLong(GatfFunctionHandler.handleFunction("-number( 10 )"))).isBetween(-9L, 0L);
        assertThat(Integer.parseInt(GatfFunctionHandler.handleFunction("number(3, 5)"))).isBetween(3, 5);
        assertThat(GatfFunctionHandler.handleFunction("alpha(3)")).matches("[A-Za-z]{3}");
        assertThat(GatfFunctionHandler.handleFunction("alphanum(7)")).matches("[A-Za-z0-9]{7}");
        assertThat(Double.parseDouble(GatfFunctionHandler.handleFunction("decimal(2.5)"))).isBetween(0.0, 2.5);
        assertThat(Double.parseDouble(GatfFunctionHandler.handleFunction("decimal(1.5,2.5)"))).isBetween(1.5, 2.5);
        assertThat(GatfFunctionHandler.handleFunction(" boolean ")).isIn("true", "false");
    }

    @Test
    void datesFormatNowAndApplyOffsets() throws Exception {
        String fmt = "yyyy-MM-dd";
        SimpleDateFormat f = new SimpleDateFormat(fmt);
        assertThat(GatfFunctionHandler.handleFunction("date(" + fmt + ")")).isEqualTo(f.format(new java.util.Date()));
        Calendar c = Calendar.getInstance();
        c.add(Calendar.DAY_OF_YEAR, 2);
        String plus2 = GatfFunctionHandler.handleFunction("date(" + fmt + " + 2d)");
        assertThat(plus2).isIn(f.format(c.getTime()), f.format(new java.util.Date(c.getTimeInMillis() + 86_400_000L)));
        for (String unit : new String[] {"y", "M", "h", "m", "s", "S"}) {
            assertThat(GatfFunctionHandler.handleFunction("date(" + fmt + " - 1" + unit + ")")).matches("\\d{4}-\\d{2}-\\d{2}");
        }
        // Δ187 fix: a minus offset used to match the plain-format branch and print "2026-11-16 - 12026"
        assertThat(GatfFunctionHandler.handleFunction("date(yyyy - 1y)")).isEqualTo(String.valueOf(Calendar.getInstance().get(Calendar.YEAR) - 1));
        assertThatThrownBy(() -> GatfFunctionHandler.handleFunction("date(qqq + 1d)")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void unknownFunctionsReturnNull() {
        assertThat(GatfFunctionHandler.handleFunction("colour")).isNull();
        assertThat(GatfFunctionHandler.handleFunction("number(x)")).isNull();
        assertThat(GatfFunctionHandler.handleFunction("")).isNull();
    }

    @Test
    void executeCmdCapturesStdoutAndStderr() {
        StringBuilder out = new StringBuilder();
        StringBuilder err = new StringBuilder();
        List<String> cmd = new ArrayList<>(List.of("echo hi; echo oops 1>&2"));
        GatfFunctionHandler.executeCmd(cmd, out, err, true);
        assertThat(out.toString()).isEqualTo("hi\n");
        assertThat(err.toString()).isEqualTo("oops\n");
        StringBuilder direct = new StringBuilder();
        GatfFunctionHandler.executeCmd(new ArrayList<>(List.of("echo", "a b")), direct, null, false);
        assertThat(direct.toString()).isEqualTo("a b\n");
        GatfFunctionHandler.executeCmd(null, out, err, true);   // no-op
    }
}
