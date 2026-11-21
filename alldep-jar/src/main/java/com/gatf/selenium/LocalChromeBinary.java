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

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Δ233: where {@code GATF_CHROME_BINARY} / {@code -Dgatf.chrome.binary} applies. Every LOCAL Chrome launch (plain
 * {@code open chrome}, {@code -hdl}/{@code -dkr} without a Grid, worker contexts, the debugger's debuggee JVM, the
 * recorder) uses it; a Grid or device-cloud session never does (the browser lives on the remote node).
 * Pure: no Selenium types.
 */
public final class LocalChromeBinary {

	public static final String ENV = "GATF_CHROME_BINARY";
	public static final String PROP = "gatf.chrome.binary";

	private LocalChromeBinary() {}

	/** The configured override, env first, then the system property; null when neither is set (or blank). */
	public static String configured(String env, String prop) {
		String v = env != null && !env.trim().isEmpty() ? env : prop;
		return v == null || v.trim().isEmpty() ? null : v.trim();
	}

	public static String configured() {
		return configured(System.getenv(ENV), System.getProperty(PROP));
	}

	/**
	 * JVM options that carry {@code -Dgatf.chrome.binary} into a child JVM (the debuggee). The env var is inherited by
	 * the child process anyway; the system property is not, so a debugged {@code open chrome} ignored it.
	 */
	public static List<String> jvmForwardArgs(Map<String, String> props) {
		String v = props == null ? null : props.get(PROP);
		if (v == null || v.trim().isEmpty()) return Collections.emptyList();
		return Collections.singletonList("-D" + PROP + "=" + v.trim());
	}

	/**
	 * The binary path for the recorder's visible Chrome: the override, except {@code headless-shell} (a recorder needs a
	 * visible window, so that request keeps the Chrome Selenium Manager finds). Null: no override.
	 */
	public static String recorderBinary(String configured) {
		if (configured == null) return null;
		String t = configured.trim().toLowerCase(java.util.Locale.ROOT);
		if (t.equals("headless-shell") || t.equals("chrome-headless-shell")) return null;   // ChromeForTesting.isHeadlessShellRequest
		return configured;
	}
}
