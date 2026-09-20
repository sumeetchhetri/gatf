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
package com.gatf.contract;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Δ167 — loads the spec, reads a run's recorded requests and computes the drift map (CLI and {@code /api/drift}). */
public final class DriftReport {

    private DriftReport() {}

    /**
     * @param specName the spec as named in the report and as matched against the cases' {@code contract} spec part
     * @param bases    base-path overrides; null or empty = the spec's servers / basePath
     */
    public static Map<String, Object> build(File spec, String specName, List<Path> inputs, Path relTo, List<String> bases) throws Exception {
        return build(spec, specName, DriftSources.read(inputs, relTo, null), bases);
    }

    /** Same, over requests already read (the console reads once to learn the cases' contract specs). */
    public static Map<String, Object> build(File spec, String specName, DriftSources.Result r, List<String> bases) throws Exception {
        SpecDoc sd = SpecDoc.load(spec);
        if (!sd.root.isObject() || !(sd.root.has("openapi") || sd.root.has("swagger")) || !sd.root.path("paths").isObject())
            throw new IllegalArgumentException("not an OpenAPI 3 / Swagger 2 document with paths: " + specName);
        LiveDrift.Options o = new LiveDrift.Options();
        o.bases = bases == null || bases.isEmpty() ? null : bases;
        Map<String, Object> out = LiveDrift.compute(sd, specName, r.observations, o);
        out.put("read", r.read);
        out.put("skipped", r.skipped);
        out.put("contractSpecs", new ArrayList<String>(r.contractSpecs));
        return out;
    }
}
