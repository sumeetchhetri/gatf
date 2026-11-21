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
package com.gatf.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

class ShufflerTest {

    private static List<String> items(int n) {
        List<String> l = new ArrayList<String>();
        for (int i = 0; i < n; i++) l.add("t" + i);
        return l;
    }

    @Test
    void sameSeedGivesTheSameOrderTwice() {
        List<String> a = Shuffler.order(items(30), 42L, Function.identity());
        List<String> b = Shuffler.order(items(30), 42L, Function.identity());
        assertThat(a).isEqualTo(b).containsExactlyInAnyOrderElementsOf(items(30)).isNotEqualTo(items(30));
    }

    @Test
    void differentSeedsGiveDifferentOrders() {
        assertThat(Shuffler.order(items(30), 1L, Function.identity()))
                .isNotEqualTo(Shuffler.order(items(30), 2L, Function.identity()));
    }

    @Test
    void orderDoesNotDependOnHowTheItemsWereListed() {
        List<String> rev = items(30);
        Collections.reverse(rev);
        assertThat(Shuffler.order(rev, 7L, Function.identity())).isEqualTo(Shuffler.order(items(30), 7L, Function.identity()));
    }

    @Test
    void aSubsetKeepsItsRelativeOrder() {
        List<String> all = Shuffler.order(items(30), 9L, Function.identity());
        List<String> some = new ArrayList<String>(items(30));
        some.removeIf(s -> s.endsWith("3") || s.endsWith("7"));
        List<String> expected = new ArrayList<String>(all);
        expected.retainAll(some);
        assertThat(Shuffler.order(some, 9L, Function.identity())).isEqualTo(expected);
    }

    @Test
    void repeatedKeysAreDeterministic() {
        List<String> dup = Arrays.asList("a", "a", "b", "a", "c");
        assertThat(Shuffler.order(dup, 5L, Function.identity())).isEqualTo(Shuffler.order(dup, 5L, Function.identity()))
                .containsExactlyInAnyOrderElementsOf(dup);
    }

    @Test
    void groupedKeepsEachFileTogether() {
        List<String> cases = new ArrayList<String>();
        for (String f : new String[] { "f1", "f2", "f3", "f4" }) for (int i = 0; i < 6; i++) cases.add(f + ":c" + i);
        Function<String, String> file = s -> s.substring(0, 2);
        List<String> out = Shuffler.grouped(cases, 11L, file, Function.identity());
        assertThat(out).containsExactlyInAnyOrderElementsOf(cases).isEqualTo(Shuffler.grouped(cases, 11L, file, Function.identity()));
        List<String> fileOrder = new ArrayList<String>();
        for (String s : out) if (fileOrder.isEmpty() || !fileOrder.get(fileOrder.size() - 1).equals(file.apply(s))) fileOrder.add(file.apply(s));
        assertThat(fileOrder).hasSize(4);   // contiguous: each file appears as one block
    }

    @Test
    void apiOrderKeepsTheAuthCaseFirstAndPinnedSequencesLast() {
        List<String> cases = new ArrayList<String>(Arrays.asList("auth", "f1:a", "f1:b", "f1:c", "f2:a", "f2:b", "seq:1", "seq:2", "seq:3"));
        List<String> out = Shuffler.apiOrder(cases, 3L, s -> s.equals("auth"), s -> s.startsWith("seq:"),
                s -> s.contains(":") ? s.substring(0, s.indexOf(':')) : s, Function.identity());
        assertThat(out.get(0)).isEqualTo("auth");
        assertThat(out.subList(6, 9)).containsExactly("seq:1", "seq:2", "seq:3");
        assertThat(out.subList(1, 6)).containsExactlyInAnyOrder("f1:a", "f1:b", "f1:c", "f2:a", "f2:b");
        boolean anyMoved = false;
        for (long seed = 1; seed < 20 && !anyMoved; seed++) {
            anyMoved = !Shuffler.apiOrder(cases, seed, s -> s.equals("auth"), s -> s.startsWith("seq:"),
                    s -> s.contains(":") ? s.substring(0, s.indexOf(':')) : s, Function.identity()).equals(cases);
        }
        assertThat(anyMoved).isTrue();
    }

    @Test
    void permuteRunsMovesOnlyAdjacentCallsAndKeepsBarriersAndComments() {
        List<String> stmts = Arrays.asList("goto", "@a", "//x", "@b", "@c", "click", "@d", "@e", "@f", "@g");
        List<String> out = Shuffler.permuteRuns(stmts, s -> s.startsWith("@"), s -> s.startsWith("//"), Function.identity(), 4L);
        assertThat(out.get(0)).isEqualTo("goto");
        assertThat(out.get(2)).isEqualTo("//x");
        assertThat(out.get(5)).isEqualTo("click");
        assertThat(Arrays.asList(out.get(1), out.get(3), out.get(4))).containsExactlyInAnyOrder("@a", "@b", "@c");
        assertThat(out.subList(6, 10)).containsExactlyInAnyOrder("@d", "@e", "@f", "@g");
        assertThat(out).isEqualTo(Shuffler.permuteRuns(stmts, s -> s.startsWith("@"), s -> s.startsWith("//"), Function.identity(), 4L));
    }

    @Test
    void permuteRunsWithoutASeedIsTheSameList() {
        List<String> stmts = Arrays.asList("@a", "@b");
        assertThat(Shuffler.permuteRuns(stmts, s -> true, s -> false, Function.identity(), null)).isSameAs(stmts);
    }

    @Test
    void seedsParseAndValidate() {
        assertThat(Shuffler.parseSeed("123", "--shuffle")).isEqualTo(123L);
        assertThat(Shuffler.parseSeed("-5", "--shuffle")).isEqualTo(-5L);
        assertThat(Shuffler.parseSeed("+5", "--shuffle")).isEqualTo(5L);
        assertThatThrownBy(() -> Shuffler.parseSeed("abc", "--shuffle")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("--shuffle");
        assertThatThrownBy(() -> Shuffler.parseSeed("99999999999999999999", "--shuffle")).isInstanceOf(IllegalArgumentException.class);
        for (int i = 0; i < 100; i++) assertThat(Shuffler.newSeed()).isBetween(1L, 999_999_999L);
    }
}
