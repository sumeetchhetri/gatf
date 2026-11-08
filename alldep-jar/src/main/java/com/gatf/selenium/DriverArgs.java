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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Δ233: a driver config's {@code arguments} string → one browser switch per argv entry, quote-aware.
 *
 * <p>Rules (shell-like, no variable expansion):
 * <ul>
 * <li>unquoted whitespace separates switches;</li>
 * <li>a quote opens a quoted value only at the start of a switch or right after {@code =}
 *     ({@code --b="x y"}, {@code '--ua=a b'}), and only when it has a closing match; any other quote is a literal
 *     character, so a quote-free config such as {@code --user-agent=Bob's --headless=new} splits as it always did;</li>
 * <li>{@code '...'} is literal (no escapes inside);</li>
 * <li>{@code "..."} follows the Windows argv rule: backslashes are literal unless they precede a quote; there 2n
 *     backslashes give n and end the value, 2n+1 give n and a literal quote ({@code "C:\dir\\"} is {@code C:\dir\});</li>
 * <li>outside quotes, {@code \"} and {@code \'} are literal quotes; any other backslash is kept;</li>
 * <li>quotes are removed: {@code --b="x y"} → the single switch {@code --b=x y}; {@code ""} is an empty switch.</li>
 * </ul>
 * Pure: no Selenium types, so it is tested without a browser.
 */
public final class DriverArgs {

	private DriverArgs() {}

	/** True when {@link #split} gives exactly the old whitespace split (blank counts as true): codegen output is unchanged then. */
	public static boolean splitsLikeWhitespace(String args) {
		if (args == null || args.trim().isEmpty()) return true;
		return split(args).equals(Arrays.asList(args.trim().split("\\s+")));
	}

	/** The switches in {@code args}, in order; empty for null or blank. */
	public static List<String> split(String args) {
		List<String> out = new ArrayList<String>();
		if (args == null) return out;
		StringBuilder cur = new StringBuilder();
		boolean inToken = false;
		int n = args.length();
		for (int i = 0; i < n; i++) {
			char c = args.charAt(i);
			if (Character.isWhitespace(c)) {
				if (inToken) { out.add(cur.toString()); cur.setLength(0); inToken = false; }
				continue;
			}
			if ((c == '"' || c == '\'') && (!inToken || (cur.length() > 0 && cur.charAt(cur.length() - 1) == '='))) {
				int end = close(args, i, c);
				if (end >= 0) {
					if (c == '\'') cur.append(args, i + 1, end);
					else cur.append(unescapeDouble(args.substring(i + 1, end)));
					i = end;
					inToken = true;
					continue;
				}
			}
			if (c == '\\' && i + 1 < n && (args.charAt(i + 1) == '"' || args.charAt(i + 1) == '\'')) {
				cur.append(args.charAt(++i));
			} else {
				cur.append(c);
			}
			inToken = true;
		}
		if (inToken) out.add(cur.toString());
		return out;
	}

	/** Index of the quote closing the one at {@code open}, or -1 (then the opening quote is a literal character). */
	static int close(String s, int open, char q) {
		if (q == '\'') return s.indexOf('\'', open + 1);
		int j = open + 1, n = s.length();
		while (j < n) {
			char d = s.charAt(j);
			if (d == '\\') {
				int k = j;
				while (k < n && s.charAt(k) == '\\') k++;
				if (k < n && s.charAt(k) == '"') {
					if ((k - j) % 2 == 0) return k;
					j = k + 1;
				} else {
					j = k;
				}
			} else if (d == '"') {
				return j;
			} else {
				j++;
			}
		}
		return -1;
	}

	/** The Windows argv rule for the inside of "...", whose end is the closing quote. */
	static String unescapeDouble(String in) {
		StringBuilder b = new StringBuilder();
		int n = in.length();
		for (int i = 0; i < n; i++) {
			char c = in.charAt(i);
			if (c != '\\') { b.append(c); continue; }
			int k = i;
			while (k < n && in.charAt(k) == '\\') k++;
			int bs = k - i;
			if (k < n && in.charAt(k) == '"') {          // 2n+1 backslashes + quote (inside: always odd)
				for (int t = 0; t < bs / 2; t++) b.append('\\');
				b.append('"');
				i = k;
			} else if (k == n) {                          // the run before the closing quote: even, halve it
				for (int t = 0; t < bs / 2; t++) b.append('\\');
				i = k - 1;
			} else {
				for (int t = 0; t < bs; t++) b.append('\\');
				i = k - 1;
			}
		}
		return b.toString();
	}

	/** Inverse of {@link #split}: {@code split(join(l))} equals {@code l} for any list. */
	public static String join(List<String> switches) {
		StringBuilder b = new StringBuilder();
		for (String s : switches) {
			if (b.length() > 0) b.append(' ');
			b.append(quote(s));
		}
		return b.toString();
	}

	static String quote(String s) {
		boolean plain = !s.isEmpty();
		for (int i = 0; i < s.length() && plain; i++) {
			char c = s.charAt(i);
			if (Character.isWhitespace(c) || c == '"' || c == '\'') plain = false;
		}
		if (plain) return s;
		if (s.indexOf('\'') < 0) return "'" + s + "'";
		StringBuilder b = new StringBuilder("\"");   // has a ': double quotes with the Windows argv escaping
		int bs = 0;
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '\\') { bs++; continue; }
			for (int t = 0; t < (c == '"' ? 2 * bs + 1 : bs); t++) b.append('\\');
			bs = 0;
			b.append(c);
		}
		for (int t = 0; t < 2 * bs; t++) b.append('\\');
		return b.append('"').toString();
	}

	/**
	 * The user's switches without the GATF-managed ones, then every managed switch once (the quote-aware form of
	 * {@code Command.withManagedArgs}; empty switches are dropped, as there).
	 */
	public static List<String> withManaged(String userArgs, String... managed) {
		Set<String> m = new LinkedHashSet<String>();
		Collections.addAll(m, managed);
		List<String> out = new ArrayList<String>();
		for (String t : split(userArgs)) {
			if (!t.isEmpty() && !m.contains(t)) out.add(t);
		}
		out.addAll(m);
		return out;
	}
}
