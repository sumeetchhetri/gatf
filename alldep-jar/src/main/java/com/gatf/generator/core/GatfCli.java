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

import java.io.FileInputStream;
import java.io.InputStream;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.RunOverrides;
import com.gatf.executor.core.TestFilter;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.distributed.DistributedGatfListener;
import com.gatf.log.GatfLogging;
import com.gatf.log.RunConsole;
import com.gatf.selenium.Command;
import com.gatf.ui.GatfConfigToolUtil;

/**
 * G8 — the CLI entry for every mode (-generator / -executor / -selenium / -configtool / -listener /
 * -validate-sel), extracted from GatfTestGeneratorUtil.main (still the jar's Main-Class; it delegates).
 * Fixes: a -generator config that is neither .xml nor .json showed an NPE instead of the help text, and
 * the process always exited 0 even on invalid usage or failure.
 */
public final class GatfCli {

	private GatfCli() {}

    public static void main(String[] args) throws Exception
    {
		// Install ByteBuddy agent programmatically
        //ByteBuddyAgent.install();

    	System.setProperty("java.util.logging.manager", "org.apache.logging.log4j.jul.LogManager");
    	boolean showHelp = false;
    	int exitCode = 0;
    	if(args.length>=1) {
    		if(args.length>1 && args[0].equals("-generator") && !args[1].trim().isEmpty())
    		{
    			GatfConfiguration config = null;
    			
    			if(args[1].trim().endsWith(".xml")) {
    				InputStream io = new FileInputStream(args[1]);
		    		config = (GatfConfiguration) WorkflowContextHandler.XOM.readValue(io, GatfConfiguration.class);
    			} else if(args[1].trim().endsWith(".json")) {
    				InputStream io = new FileInputStream(args[1]);
    				config = WorkflowContextHandler.OM.readValue(io, GatfConfiguration.class);
    			} else {
    				showHelp = true;
    			}
	    		
	    		if(config != null) {
	    		GatfTestGeneratorUtil testGenerator = new GatfTestGeneratorUtil();
	    		testGenerator.setDebugEnabled(config.isDebugEnabled());
	    		testGenerator.setEnabled(config.isEnabled());
	    		testGenerator.setRequestDataType(config.getRequestDataType());
	    		testGenerator.setTestPaths(config.getTestPaths());
	    		testGenerator.setSoapWsdlKeyPairs(config.getSoapWsdlKeyPairs());
	    		testGenerator.setUrlPrefix(config.getUrlPrefix());
	    		testGenerator.setResourcepath(config.getResourcepath());
	    		testGenerator.setOutDataType(config.getResponseDataType()); 
	    		testGenerator.setOverrideSecure(config.isOverrideSecure());
	    		testGenerator.setUrlSuffix(config.getUrlSuffix());
	    		testGenerator.setUseSoapClient(config.isUseSoapClient());
	    		testGenerator.setTestCaseFormat(config.getTestCaseFormat());
	    		testGenerator.setPostmanCollectionVersion(config.getPostmanCollectionVersion());
	    		testGenerator.setOverrideSecure(config.isOverrideSecure());
	    		testGenerator.execute();
	    		}
    		}
    		else if(args.length>1 && (args[0].equals("-executor") || args[0].equals("-selenium")) && !args[1].trim().isEmpty())
    		{
    			exitCode = runSuite(args);
    		}
    		else if(args[0].equals("test"))
    		{
    			// Q7: `gatf test [config] [--grep ..] [--tag ..] [--reporter ..] [--trace ..] [--retries N] [--workers N]`
    			TestCommandArgs t = null;
    			com.gatf.rerun.LastFailed lastFailed = null;   // Δ235
    			try {
    				t = TestCommandArgs.parse(java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")));
    				TestFilter f = new TestFilter(t.grep, t.grepInvert, t.tags);   // invalid regex -> IllegalArgumentException
    				f = f.focusing(t.focus);   // Δ181: --focus ANDs with --grep/--tag (what --watch's focused re-runs pass)
    				RunOverrides.set(t.traceMode, t.retries, t.workers, t.forbidOnly);          // invalid --trace -> IllegalArgumentException
    				RunOverrides.setShard(t.shard);                                              // M7: --shard i/n
    				RunOverrides.setUpdateSnapshots(t.updateSnapshots);                          // M9
    				RunConsole.setFailOnWarned(t.failOnWarned);                                  // 6.0: --fail-on-warned (Δ234)
    				if (t.shuffle) {
    					// Δ236: --shuffle [seed]: print the seed so the order can be replayed; --watch / --matrix child runs reuse it
    					long seed = t.shuffleSeed != null ? t.shuffleSeed : com.gatf.order.Shuffler.newSeed();
    					RunOverrides.setShuffle(seed);
    					args = TestCommandArgs.pinShuffle(args, seed);
    					System.out.println(com.gatf.order.RunOrder.describe(seed));
    				}
    				// Δ173: --env NAME selects the environment profile (else GATF_ENV, else the config's defaultProfile)
    				com.gatf.executor.env.EnvProfiles.setCliEnv(t.env);
    				com.gatf.executor.perf.LoadConfigOverlay.useForRun(t.loadConfig, new java.io.File(System.getProperty("user.dir")));   // Δ168: --load-config
    				TestFilter.activate(f);
    				String note = f.isEmpty() ? null : f.describe();
    				if (RunOverrides.shard() != null) note = (note == null ? "" : note + ", ") + RunOverrides.shard().describe();
    				if (com.gatf.order.RunOrder.seed() != null) note = (note == null ? "" : note + ", ") + "shuffle seed " + com.gatf.order.RunOrder.seed();   // Δ236
    				RunConsole.setFilterNote(note);
    				RunConsole.setShard(RunOverrides.shard() == null ? null : RunOverrides.shard().toString());
    				if (t.reporters != null) {
    					// Q11: the docs reporter needs the JSON results
    					String rep = t.reporters.toLowerCase();
    					if (rep.contains("docs") && !rep.contains("json")) rep += ",json";
    					System.setProperty("gatf.reporters", rep);
    				}
    				if (t.changed != null) {
    					// Δ156: `--changed <git-range> [--explain]`: leave out the UI scripts the change provably can't reach
    					ChangedCli.Plan plan = ChangedCli.plan(t, new java.io.File(System.getProperty("user.dir")), System.out);
    					if (plan.done) {
    						exitCode = plan.exitCode;   // --explain, or no script is affected: nothing runs
    						t = null;
    					} else if (!plan.exclude.isEmpty()) {
    						f = f.excludingScripts(plan.exclude, plan.note);
    						TestFilter.activate(f);
    						RunConsole.setFilterNote(note == null ? plan.note : note + ", " + plan.note);
    					}
    				}
    				if (t != null && t.lastFailed != null) {
    					// Δ235: `--last-failed[=warned] [--from report]`: only the earlier run's failed tests (read before out/ is cleaned)
    					lastFailed = com.gatf.rerun.LastFailed.plan(t.config, t.from, t.lastFailed, new java.io.File(System.getProperty("user.dir")), System.out, System.err);
    					if (lastFailed.done) {
    						exitCode = lastFailed.exitCode;   // nothing failed (0) or no readable report (2): nothing runs
    						t = null;
    					} else {
    						f = lastFailed.apply(f);
    						TestFilter.activate(f);
    						RunConsole.setFilterNote(note == null ? lastFailed.note() : note + ", " + lastFailed.note());
    						String rep = com.gatf.rerun.LastFailed.reporters(System.getProperty("gatf.reporters"));   // the merge needs the JSON
    						if (rep != null) System.setProperty("gatf.reporters", rep);
    						if (t.env == null && System.getenv(com.gatf.executor.env.EnvProfiles.ENV_VAR) == null && lastFailed.env() != null) {
    							com.gatf.executor.env.EnvProfiles.setCliEnv(lastFailed.env());   // the earlier run's profile, unless one is chosen
    							System.out.println("  --last-failed: environment profile " + lastFailed.env() + " (from the earlier run)");
    						}
    					}
    				}
    			} catch (IllegalArgumentException e) {
    				System.err.println("gatf test: " + e.getMessage());
    				t = null;
    				exitCode = 1;
    			}
    			if (t != null && t.watch) {
    				// M15: `gatf test --watch` — each run is a child JVM; this process only watches
    				exitCode = WatchMode.run(java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")), System.in, System.out);
    			} else if (t != null && t.matrix != null) {
    				// Δ175: --matrix: one child run per row (profile x browser x data row), merged into <out>/
    				com.gatf.executor.matrix.MatrixRunner.Outcome mo = com.gatf.executor.matrix.MatrixRunner.run(t.config, t.matrix, t.shard, t.env,
    						java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")), System.out, System.err);
    				exitCode = mo.exitCode;
    				if (mo.mergedDir != null && t.reporters != null && t.reporters.toLowerCase().contains("docs")) {
    					postMatrixDocs(t.config, mo.mergedDir);
    				}
    			} else if (t != null) {
    				exitCode = runSuite(new String[] { "-executor", t.config });
    				if (lastFailed != null) lastFailed.afterRun(RunConsole.reportDir(), GatfLogging.out());   // Δ235: merged, rerun: true
    				if (t.reporters != null && t.reporters.toLowerCase().contains("docs")) {
    					postRunDocs(t.config);
    				}
    			}
    		}
    		else if(args[0].equals("docs"))
    		{
    			// Q11: test-case documents + traceability matrix + coverage (xlsx/csv)
    			exitCode = DocsCli.run(java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")), System.out, System.err);
    		}
    		else if(args[0].equals("import"))
    		{
    			// Q2: `gatf import <playwright|jmeter|curl|postman|har|openapi> <file|-> [-o out] [--name ..] [--filter ..] [--force]`
    			exitCode = ImportCli.run(java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")), System.out, System.err);
    		}
    		else if(args[0].equals("export"))
    		{
    			// Δ160: `gatf export playwright <file.sel|dir> [-o out] [--strict-locators] [--force]` (seleasy -> Playwright TS)
    			exitCode = ExportCli.run(java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")), System.out, System.err);
    		}
    		else if(args[0].equals("plan"))
    		{
    			// Δ151: `gatf plan <crawl-coverage.json> [-o plan.json] [--md plan.md] [--config cfg] [--no-ai] [--max-routes N] [--coverage-run dir] [--force]`
    			exitCode = PlanCli.run(java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")), System.out, System.err);
    		}
    		else if(args[0].equals("generate"))
    		{
    			// Δ152: `gatf generate <n>-plan.json [-o dir] [--config cfg] [--ai|--no-ai] [--include-side-effects] [--force]`
    			exitCode = GenerateCli.run(java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")), System.out, System.err);
    		}
    		else if(args[0].equals("merge-reports"))
    		{
    			// M7: `gatf merge-reports <dir>... [-o out]` joins the out dirs of a sharded run into one report
    			exitCode = com.gatf.log.ReportMerger.run(java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")), System.out, System.err);
    		}
    		else if(args[0].equals("drift"))
    		{
    			// Δ167: `gatf drift <spec> <run-dir|file>... [-o dir] [--base path] [--fail-on-drift]` (OpenAPI spec vs. what runs did)
    			exitCode = DriftCli.run(java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")), System.out, System.err);
    		}
    		else if(args[0].equals("mcp"))
    		{
    			// M14: `gatf mcp [--root dir]` — MCP stdio server for coding agents (stdout is the protocol channel)
    			exitCode = com.gatf.mcp.McpCli.run(java.util.Arrays.copyOfRange(args, 1, args.length), new java.io.File(System.getProperty("user.dir")), System.in, System.out, System.err);
    		}
    		else if(args.length>3 && args[0].equals("-configtool") && !args[1].trim().isEmpty() 
    				&& !args[2].trim().isEmpty() && !args[3].trim().isEmpty())
    		{
    			GatfConfigToolUtil.main(args);
    		}
    		else if(args[0].equals("-listener"))
    		{
    			DistributedGatfListener.main(args);
    		}
    		else if(args[0].equals("-validate-sel"))
    		{
    			// Δ163o: exit 1 on FAILURE (it always exited 0, so a CI step using it could not fail)
    			try {
    				exitCode = validateSelExit(Command.validateSel(args, null, false), System.err);
    			} catch (Exception e) {   // e.g. no config in the workdir: a message, not a stack trace
    				System.err.println("Validation failed: " + (e.getMessage() != null ? e.getMessage() : e.toString()));
    				exitCode = 1;
    			}
    		}
    		else
    		{
    			showHelp = true;
    		}
    	} else {
    		showHelp = true;
    	}
    	
    	if(showHelp) {
    		System.out.println("Invalid invocation - valid invocation options are, \n" +
					"java -jar gatf-plugin-{version}.jar " + TestCommandArgs.USAGE.substring("gatf ".length()).replace("\n", "\n    ") + "\n" +
					"java -jar gatf-plugin-{version}.jar " + ImportCli.USAGE.substring("gatf ".length()) + "\n" +
					"java -jar gatf-plugin-{version}.jar " + ExportCli.USAGE.substring("gatf ".length()) + "\n" +
					"java -jar gatf-plugin-{version}.jar " + DocsCli.USAGE.substring("gatf ".length()) + "\n" +
					"java -jar gatf-plugin-{version}.jar " + PlanCli.USAGE.substring("gatf ".length()) + "\n" +
					"java -jar gatf-plugin-{version}.jar " + GenerateCli.USAGE.substring("gatf ".length()) + "\n" +
					"java -jar gatf-plugin-{version}.jar " + com.gatf.log.ReportMerger.USAGE.substring("gatf ".length()) + "\n" +
					"java -jar gatf-plugin-{version}.jar " + com.gatf.mcp.McpCli.USAGE.substring("gatf ".length()) + "\n" +
					"java -jar gatf-plugin-{version}.jar " + DriftCli.USAGE.substring("gatf ".length()) + "\n" +
					"java -jar gatf-plugin-{version}.jar -generator {generator-config-file}.xml\n" +
					"java -jar gatf-plugin-{version}.jar -executor {executor-config-file}.xml\n" +
					"java -jar gatf-plugin-{version}.jar -selenium {selenium-config-file}.xml\n" +
					"java -jar gatf-plugin-{version}.jar -configtool {http_port} {ip_address} {project_folder}\n" + 
					"java -jar gatf-plugin-{version}.jar -validate-sel {file-name/relative/to/workdir} [{config-file} [{workdir, default /workdir}]]   (exits 1 when the script does not validate)\n" + 
					"java -jar gatf-plugin-{version}.jar -listener\n" +
					"Exit codes: 0 = every test passed; 1 = invalid usage, a failed or aborted run (a browser that cannot start fails its script); " +
					"2 = the run finished but executed no test (Δ230), a --grep/--tag/--focus filter or the tests a --last-failed report names matched no test (Δ240c), or gatf test --last-failed found no readable report (Δ235); an empty --shard and --last-failed with nothing failed exit 0; " +
					"3 = the tests passed but an slo threshold was breached (Δ169).\n");
    	}
    	
		System.exit(showHelp ? 1 : exitCode);   // non-zero on invalid usage, an aborted run, or any failed test
    }

    /** Q11: `--reporter …,docs` — documents with this run's status into <report dir>/docs. Never changes the exit code. */
    private static void postRunDocs(String config) {
    	try {
    		String dir = RunConsole.reportDir();
    		if (dir == null) return;
    		com.gatf.docs.TestDocsGenerator.Options o = new com.gatf.docs.TestDocsGenerator.Options();
    		o.outDir = new java.io.File(dir, "docs").toPath();
    		java.io.File res = new java.io.File(dir, "gatf-results.json");
    		if (res.isFile()) o.resultsFile = res.toPath();
    		DocsCli.generate(java.util.Collections.singletonList(config), new java.io.File(System.getProperty("user.dir")), o, GatfLogging.out());
    	} catch (Exception e) {
    		System.err.println("gatf test: docs not written: " + e.getMessage());
    	}
    }

    /** Δ175: `--matrix … --reporter …,docs`: documents with the merged matrix results into <out>/docs. Never changes the exit code. */
    private static void postMatrixDocs(String config, java.io.File mergedDir) {
    	try {
    		com.gatf.docs.TestDocsGenerator.Options o = new com.gatf.docs.TestDocsGenerator.Options();
    		o.outDir = new java.io.File(mergedDir, "docs").toPath();
    		o.resultsFile = new java.io.File(mergedDir, "gatf-results.json").toPath();
    		DocsCli.generate(java.util.Collections.singletonList(config), new java.io.File(System.getProperty("user.dir")), o, System.out);
    	} catch (Exception e) {
    		System.err.println("gatf test: docs not written: " + com.gatf.secret.Redactor.mask(String.valueOf(e.getMessage())));
    	}
    }

    /**
     * Runs an API or UI suite with the CLI reporter: quiet console, a detailed log file, CI reports, and an exit code
     * of 1 when any test failed or the run aborted. {@code args} = {"-executor"|"-selenium", config}.
     */
    private static int runSuite(String[] args) {
    	// must precede log4j initialisation
    	GatfLogging.initForRun();
    	RunConsole.activate();
    	try {
    		GatfTestCaseExecutorUtil.main(args);
    		int failed = RunConsole.finish();
    		int rc = suiteExit(failed, RunConsole.lastTotal());
    		if (rc == EXIT_NOTHING_RAN) {   // Δ230: exit 2, not 1, so CI can tell "nothing ran" from "a test failed"
    			GatfLogging.out().println("  Exit 2: no test was executed (every test was skipped before it ran; see the log).");
    		}
    		return com.gatf.executor.perf.slo.SloGate.exitCode(rc, GatfLogging.out());   // Δ169: 3 = SLO breached
    	} catch (Throwable e) {
    		// Throwable, not Exception: execute() wraps every failure in an AssertionError, so a UI run whose scripts
    		// failed (GatfRunTimeErrors) used to escape here with no summary and no CI reports.
    		Throwable cause = (e instanceof AssertionError && e.getCause() != null) ? e.getCause() : e;
    		for (Throwable c = cause; c != null; c = c.getCause()) {
    			if (c instanceof com.gatf.executor.core.ShardSplitter.EmptyShardException) {
    				// M7: more shards than files: this shard has nothing to run, which is not a failure
    				GatfLogging.out().println("  " + c.getMessage());
    				return RunConsole.finish() > 0 ? 1 : 0;
    			}
    			if (c instanceof com.gatf.executor.core.NoTestMatchedException) {
    				// Δ240c: a --grep / --tag / --focus / --last-failed selection that names no test in the suite: "nothing ran"
    				GatfLogging.out().println("  " + c.getMessage() + " (exit 2: nothing ran)");
    				return EXIT_NOTHING_RAN;
    			}
    			if (c.getCause() == c) break;
    		}
    		// Failed tests explain the exception: print the summary, not "aborted". Nothing ran (e.g. no test matched the
    		// filter, or the config failed to load): just the reason.
    		if (!RunConsole.hasResults() || RunConsole.finish() == 0) RunConsole.abort(cause);
    		return com.gatf.executor.perf.slo.SloGate.exitCode(1, GatfLogging.out());   // Δ169: prints breaches; stays 1
    	}
    }

    /**
     * Δ163o (#1): a finished run's exit code: 1 when a test failed; Δ230: {@link #EXIT_NOTHING_RAN} (2) when the run
     * completed but executed nothing (every test skipped before it was recorded), so CI does not go green with no tests.
     * A browser that cannot start is a failed script (exit 1) since Δ230. An empty shard does not get here (it exits 0
     * from the EmptyShardException path); a filter that matches nothing exits 2 too (Δ240c, NoTestMatchedException).
     */
    static int suiteExit(int failed, long total) {
        return failed > 0 ? 1 : total == 0 ? EXIT_NOTHING_RAN : 0;
    }

    /** Δ230: the exit code of a finished run that executed no test. */
    static final int EXIT_NOTHING_RAN = 2;

    /** Δ163o: -validate-sel's exit code from Command.validateSel's {"status", "error"} JSON (FAILURE or unreadable -> 1). */
    static int validateSelExit(String json, java.io.PrintStream err) {
        try {
            java.util.Map<?, ?> m = new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, java.util.Map.class);
            if ("SUCCESS".equals(m.get("status"))) return 0;
            err.println("Validation failed: " + m.get("error"));
        } catch (Exception e) {
            err.println("Validation failed: " + json);
        }
        return 1;
    }
}
