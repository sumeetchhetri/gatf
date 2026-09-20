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
package com.gatf.generator.core;

import java.io.File;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.gatf.contract.DriftHtml;
import com.gatf.contract.DriftReport;

/**
 * Δ167 — {@code gatf drift <spec> <run-dir|file>... [-o dir] [--base path] [--fail-on-drift]}: compares an OpenAPI
 * spec with what runs actually did (API report sidecars, trace HARs, .har files) and writes
 * {@code openapi-drift.json} and {@code openapi-drift.html}.
 */
final class DriftCli {

    static final String USAGE = "gatf drift <openapi-spec> <run-dir|report.data.json|trace.zip|file.har>... [-o <out-dir>] "
            + "[--base <path>]... [--fail-on-drift]";

    private DriftCli() {}

    static int run(String[] args, File cwd, PrintStream out, PrintStream err) {
        String spec = null, outDir = null;
        List<String> inputs = new ArrayList<String>(), bases = new ArrayList<String>();
        boolean failOnDrift = false;
        try {
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                switch (a) {
                    case "-o": case "--out": outDir = value(args, ++i, a); break;
                    case "--base": bases.add(value(args, ++i, a)); break;
                    case "--fail-on-drift": failOnDrift = true; break;
                    case "-h": case "--help": out.println("usage: " + USAGE); return 0;
                    default:
                        if (a.startsWith("-")) throw new IllegalArgumentException("unknown option " + a);
                        if (spec == null) spec = a;
                        else inputs.add(a);
                }
            }
            if (spec == null || inputs.isEmpty()) throw new IllegalArgumentException("a spec and at least one run folder or file are required");
            File sf = resolve(cwd, spec);
            if (!sf.isFile()) throw new IllegalArgumentException("spec not found: " + spec);
            List<Path> in = new ArrayList<Path>();
            for (String s : inputs) {
                File f = resolve(cwd, s);
                if (!f.exists()) throw new IllegalArgumentException("not found: " + s);
                in.add(f.toPath());
            }
            Map<String, Object> d = DriftReport.build(sf, spec, in, cwd.toPath(), bases);
            File od = outDir == null ? cwd : resolve(cwd, outDir);
            Files.createDirectories(od.toPath());
            File json = new File(od, "openapi-drift.json"), html = new File(od, "openapi-drift.html");
            ObjectMapper om = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
            Files.writeString(json.toPath(), om.writeValueAsString(d), StandardCharsets.UTF_8);
            Files.writeString(html.toPath(), DriftHtml.render(d), StandardCharsets.UTF_8);
            @SuppressWarnings("unchecked")
            Map<String, Object> s = (Map<String, Object>) d.get("summary");
            out.println("OpenAPI drift: " + s.get("operations") + " operations, " + s.get("tested") + " tested, " + s.get("untested") + " untested, "
                    + s.get("undocumented") + " undocumented endpoints, " + s.get("shapeDrift") + " with response shape drift ("
                    + s.get("observations") + " requests read)");
            for (Object k : (List<?>) d.get("skipped")) err.println("  skipped " + k);
            String shown = outDir == null ? "" : outDir.endsWith("/") || outDir.endsWith(File.separator) ? outDir : outDir + "/";
            out.println("Wrote " + shown + json.getName() + " and " + html.getName());
            return failOnDrift && Boolean.TRUE.equals(d.get("drift")) ? 2 : 0;
        } catch (IllegalArgumentException e) {
            err.println("gatf drift: " + e.getMessage());
            err.println("usage: " + USAGE);
            return 1;
        } catch (Exception e) {
            err.println("gatf drift: " + (e.getMessage() != null ? e.getMessage() : e.toString()));
            return 1;
        }
    }

    private static String value(String[] args, int i, String opt) {
        if (i >= args.length) throw new IllegalArgumentException(opt + " needs a value");
        return args[i];
    }

    private static File resolve(File cwd, String p) {
        File f = new File(p);
        return f.isAbsolute() ? f : new File(cwd, p);
    }
}
