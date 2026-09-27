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
package com.gatf.selenium;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

/**
 * Δ187: the seleasy {@code randomize} value forms ({@link RandomValues#randomize}): fixed-length
 * alpha/alphanumeric/numeric in each case, repeated values, ranges, the fuzzy patterns and prefixes.
 */
class RandomValuesTest {

    @RepeatedTest(3)
    void lengthAndCaseForms() {
        assertThat(RandomValues.randomize("alpha 6")).matches("[A-Za-z]{6}");
        assertThat(RandomValues.randomize("alphauc 4")).matches("[A-Z]{4}");
        assertThat(RandomValues.randomize("alphalc 4")).matches("[a-z]{4}");
        assertThat(RandomValues.randomize("alphanumeric 5")).matches("[A-Za-z0-9]{5}");
        assertThat(RandomValues.randomize("alphanumericuc 5")).matches("[A-Z0-9]{5}");
        assertThat(RandomValues.randomize("alphanumericlc 5")).matches("[a-z0-9]{5}");
        assertThat(RandomValues.randomize("numeric 3")).matches("\\d{3}|1");
        assertThat(RandomValues.randomize("ALPHA")).matches("[A-Za-z]{10}");
        assertThat(RandomValues.randomize("alpha notanumber")).matches("[A-Za-z]{10}");
    }

    @Test
    void aThirdArgumentRepeatsTheValue() {
        assertThat(RandomValues.randomize("alpha 3 4").split(" ")).hasSize(4).allMatch(p -> p.matches("[A-Za-z]{3}"));
        assertThat(RandomValues.randomize("value fixed 3")).isEqualTo("fixed fixed fixed");
        assertThat(RandomValues.randomize("value")).as("value without a value").isEmpty();
        assertThat(RandomValues.randomize("unknown 2")).isEmpty();
    }

    @RepeatedTest(5)
    void rangesStayInsideTheirBounds() {
        assertThat(Long.parseLong(RandomValues.randomize("range 10 20"))).isBetween(10L, 20L);
        assertThat(Long.parseLong(RandomValues.randomize("range"))).isBetween(0L, 99999L);
        assertThat(Long.parseLong(RandomValues.randomize("range x y"))).isBetween(0L, 99999L);
    }

    @Test
    void fuzzyPatternsJoinGroupsWithTheSeparator() {
        assertThat(RandomValues.randomize("fuzzyn -:3:2:4")).matches("\\d{3}-\\d{2}-\\d{4}");
        assertThat(RandomValues.randomize("fuzzya .:2:2")).matches("[A-Za-z]{2}\\.[A-Za-z]{2}");
        assertThat(RandomValues.randomize("fuzzyauc _:3")).matches("[A-Z]{3}");
        assertThat(RandomValues.randomize("fuzzyalc _:3:1")).matches("[a-z]{3}_[a-z]");
        assertThat(RandomValues.randomize("fuzzyan /:2:2")).matches("[A-Za-z0-9]{2}/[A-Za-z0-9]{2}");
        assertThat(RandomValues.randomize("fuzzyanuc -:4")).matches("[A-Z0-9]{4}");
        assertThat(RandomValues.randomize("fuzzyanlc -:4:x:2")).as("a bad group is skipped").matches("[a-z0-9]{4}-[a-z0-9]{2}");
    }

    @Test
    void prefixedAppendsTheClock() {
        assertThat(RandomValues.randomize("prefixed")).matches("prefixed\\d{13}");
        assertThat(RandomValues.randomize("prefixed_")).matches("prefixed__\\d{13}");
    }
}
