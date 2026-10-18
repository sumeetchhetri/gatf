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

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;

/**
 * Δ206: the training curriculum's structure, without running anything (TrainingLabsIT runs the labs). Every lab under
 * sample-project/training has a module page under docs/training and every module page has a lab; a ready module page
 * has its objectives, lesson, lab and self-check; a stub is marked TODO(stub) on both sides; every repository link in
 * the training pages resolves; every lab config and API test file binds strictly to the model; every lab script
 * transpiles through Command, start and solution alike.
 */
class TrainingCurriculumTest {

    static final Path REPO = Paths.get("").toAbsolutePath().getFileName().toString().equals("alldep-jar")
            ? Paths.get("..").toAbsolutePath().normalize() : Paths.get("").toAbsolutePath();
    static final Path LABS = REPO.resolve("sample-project/training");
    static final Path PAGES = REPO.resolve("docs/training");
    static final String TREE = "https://github.com/sumeetchhetri/gatf/tree/master/";
    /** Pages that are not a module, so have no lab of their own. */
    static final Set<String> NOT_MODULES = Set.of("index.md", "instructor-notes.md");
    static final ObjectMapper OM = WorkflowContextHandler.OM.copy().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);

    static Map<String, JsonNode> labs() throws Exception {
        Map<String, JsonNode> m = new LinkedHashMap<>();
        try (Stream<Path> s = Files.list(LABS)) {
            for (Path d : s.filter(Files::isDirectory).sorted().collect(Collectors.toList())) {
                Path lj = d.resolve("lab.json");
                if (Files.exists(lj)) m.put(d.getFileName().toString(), WorkflowContextHandler.OM.readTree(lj.toFile()));
            }
        }
        return m;
    }

    static String read(Path p) throws Exception {
        return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
    }

    @Test
    void everyLabHasItsPageAndEveryModulePageHasALab() throws Exception {
        Map<String, JsonNode> labs = labs();
        assertTrue(labs.size() >= 14, "labs: " + labs.keySet());
        List<String> problems = new ArrayList<>();
        Set<String> pagesWithLab = new LinkedHashSet<>();
        String index = read(PAGES.resolve("index.md"));
        int ready = 0;
        for (Map.Entry<String, JsonNode> e : labs.entrySet()) {
            String module = e.getKey();
            JsonNode lab = e.getValue();
            Path dir = LABS.resolve(module);
            String page = lab.path("page").asText();
            String status = lab.path("status").asText("ready");
            if (!page.startsWith("docs/training/") || !Files.exists(REPO.resolve(page))) {
                problems.add(module + ": page '" + page + "' does not exist");
                continue;
            }
            if (!pagesWithLab.add(page)) problems.add(module + ": page " + page + " is claimed by two labs");
            String text = read(REPO.resolve(page));
            String fileName = Paths.get(page).getFileName().toString();
            if (!text.contains(TREE + "sample-project/training/" + module + ")")) problems.add(page + ": does not link its lab folder " + module);
            if (!index.contains("](" + fileName + ")")) problems.add("docs/training/index.md: does not list " + fileName);
            if (status.equals("ready")) {
                ready++;
                for (String state : new String[] { "start", "solution" }) {
                    if (!Files.isDirectory(dir.resolve(state))) problems.add(module + ": no " + state + "/ folder");
                }
                if (!lab.path("runs").isArray() || lab.path("runs").size() == 0) problems.add(module + ": lab.json has no runs");
                if (!fileName.equals("capstone.md")) {
                    for (String h : new String[] { "## Objectives", "## Lesson", "## Lab", "## Self-check", "### Answers" }) {
                        if (!Pattern.compile("(?m)^" + Pattern.quote(h) + "$").matcher(text).find()) problems.add(page + ": no '" + h + "' section");
                    }
                    if (!Pattern.compile("(?m)^\\*\\*Track:\\*\\* .* · \\*\\*Time:\\*\\* \\d+ minutes").matcher(text).find()) {
                        problems.add(page + ": no 'Track · Time' line");
                    }
                }
                if (text.contains("TODO(stub)")) problems.add(page + ": a ready module still says TODO(stub)");
            } else if (status.equals("stub")) {
                if (!text.contains("TODO(stub)")) problems.add(page + ": a stub module must say TODO(stub)");
                if (!Files.exists(dir.resolve("README.md")) || !read(dir.resolve("README.md")).contains("TODO(stub)")) {
                    problems.add(module + ": a stub lab needs a README.md that says TODO(stub)");
                }
                if (lab.path("runs").size() != 0) problems.add(module + ": a stub lab has runs");
            } else {
                problems.add(module + ": unknown status '" + status + "'");
            }
        }
        try (Stream<Path> s = Files.list(PAGES)) {
            for (Path p : s.filter(x -> x.toString().endsWith(".md")).sorted().collect(Collectors.toList())) {
                String rel = "docs/training/" + p.getFileName();
                if (!NOT_MODULES.contains(p.getFileName().toString()) && !pagesWithLab.contains(rel)) problems.add(rel + ": no lab under sample-project/training points at it");
            }
        }
        if (!problems.isEmpty()) fail(String.join("\n", problems));
        assertTrue(ready >= 14, "ready labs: " + ready);   // Δ206a: every lab is written
    }

    @Test
    void everyRepositoryLinkInTheTrainingPagesResolves() throws Exception {
        List<String> problems = new ArrayList<>();
        Pattern link = Pattern.compile("https://github\\.com/sumeetchhetri/gatf/(?:tree|blob)/master/([^)\\s#]+)");
        int n = 0;
        try (Stream<Path> s = Files.list(PAGES)) {
            for (Path p : s.filter(x -> x.toString().endsWith(".md")).sorted().collect(Collectors.toList())) {
                Matcher m = link.matcher(read(p));
                while (m.find()) {
                    n++;
                    if (!Files.exists(REPO.resolve(m.group(1)))) problems.add(p.getFileName() + ": " + m.group(0) + " does not exist in the repository");
                }
            }
        }
        if (!problems.isEmpty()) fail(String.join("\n", problems));
        assertTrue(n >= 15, "repository links found: " + n);
    }

    @Test
    void everyLabConfigAndApiTestBindsStrictly() throws Exception {
        XmlMapper xom = (XmlMapper) WorkflowContextHandler.XOM.copy().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
        List<String> problems = new ArrayList<>();
        int configs = 0, cases = 0;
        for (Path f : files(LABS)) {
            String rel = LABS.relativize(f).toString().replace('\\', '/');
            String name = f.getFileName().toString();
            boolean inState = rel.contains("/start/") || rel.contains("/solution/");
            try {
                if (inState && name.startsWith("gatf-config") && name.endsWith(".json")) {
                    OM.readValue(f.toFile(), GatfExecutorConfig.class);
                    configs++;
                } else if (inState && name.endsWith(".xml") && read(f).contains("<TestCases>")) {
                    List<TestCase> tcs = xom.readValue(f.toFile(), new TypeReference<List<TestCase>>() { });
                    if (tcs == null || tcs.isEmpty()) problems.add(rel + ": no test case");
                    cases++;
                }
            } catch (Exception e) {
                problems.add(rel + ": " + e.getMessage());
            }
        }
        if (!problems.isEmpty()) fail(String.join("\n", problems));
        assertTrue(configs >= 30 && cases >= 25, "configs " + configs + ", API test files " + cases);
    }

    /** As CodegenGoldenTest does for sample-project/tests: each lab state is a project; every .sel in it transpiles. */
    @Test
    void everyLabScriptTranspiles(@TempDir Path tmp) throws Exception {
        List<String> problems = new ArrayList<>();
        int n = 0;
        for (Path f : files(LABS)) {
            if (!f.toString().endsWith(".sel")) continue;
            Path state = f;
            while (state != null && !Files.exists(state.resolve("gatf-config.json"))) state = state.getParent();
            if (state == null || !state.startsWith(LABS)) {
                problems.add(f + ": no gatf-config.json above it");
                continue;
            }
            Path work = tmp.resolve("w" + (++n));
            copy(state, work);
            GatfExecutorConfig config = Command.getConfig(work.resolve("gatf-config.json").toString(), work.toString());
            config.setTestCasesBasePath(work.toString());
            config.setOutFilesBasePath(work.toString());
            // Transpiling needs no simulators; the documents lab's mail simulator binds fixed ports
            // and would clash with itself between the start and solution states.
            if (config.getMailSimulator() != null) config.getMailSimulator().setEnabled(false);
            if (config.getHtttpServerSimulator() != null) config.getHtttpServerSimulator().setEnabled(false);
            AcceptanceTestContext ctx = new AcceptanceTestContext();
            ctx.setGatfExecutorConfig(config);
            ctx.validateAndInit(true, false);
            ctx.getWorkflowContextHandler().initializeSuiteContext(1);
            Path tests = work.resolve(config.getTestCaseDir());
            String rel = tests.relativize(work.resolve(state.relativize(f).toString())).toString().replace('\\', '/');
            try {
                Command cmd = Command.read(ctx.getResourceFile(rel), new ArrayList<String>(), ctx);
                String java = cmd.javacode();
                if (java == null || !java.contains("class ")) problems.add(LABS.relativize(f) + ": transpiled to nothing");
            } catch (Throwable e) {
                problems.add(LABS.relativize(f) + ": " + e);
            }
        }
        if (!problems.isEmpty()) fail(String.join("\n", problems));
        assertTrue(n >= 10, "lab scripts transpiled: " + n);
    }

    static List<Path> files(Path root) throws Exception {
        try (Stream<Path> s = Files.walk(root)) {
            return s.filter(Files::isRegularFile).sorted().collect(Collectors.toList());
        }
    }

    static void copy(Path from, Path to) throws Exception {
        try (Stream<Path> w = Files.walk(from)) {
            for (Path p : w.sorted(Comparator.naturalOrder()).collect(Collectors.toList())) {
                Path d = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(d);
                else {
                    Files.createDirectories(d.getParent());
                    Files.copy(p, d);
                }
            }
        }
        new File(to.toFile(), "out").mkdirs();
    }
}
