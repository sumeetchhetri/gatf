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

import java.io.Serializable;
import java.util.HashMap;
import java.util.Map;

import javax.xml.bind.annotation.XmlTransient;

import com.gatf.GatfAssert;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement;
import com.gatf.GatfPluginConfig;
import com.gatf.executor.dataprovider.GatfTestDataConfig;
import com.gatf.selenium.SeleniumDriverConfig;

/**
 * @author Sumeet Chhetri
 * The properties required to control the test suite execution
 */
@JacksonXmlRootElement(localName = "gatf-execute-config")
@JsonAutoDetect(getterVisibility=Visibility.NONE, fieldVisibility=Visibility.ANY, isGetterVisibility=Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class GatfExecutorConfig implements Serializable, GatfPluginConfig {

	private static final long serialVersionUID = 1L;
	
	private String baseUrl;
	
	private String testCasesBasePath;
	
	private String testCaseDir;
	
	private String outFilesBasePath;
	
	private String outFilesDir;
	
	private boolean authEnabled;
	
	private String authUrl;
	
	private String authExtractAuth;
	
	private String authParamsDetails;
	
	private String wsdlLocFile;
	
	private boolean soapAuthEnabled;
	
	private String soapAuthWsdlKey;
	
	private String soapAuthOperation;
	
	private String soapAuthExtractAuth;
	
	private Integer numConcurrentExecutions;
	
	private boolean httpCompressionEnabled;
	
	private Integer httpConnectionTimeout;
	
	private Integer httpRequestTimeout;
	
	private Integer concurrentUserSimulationNum;
	
	private String testDataConfigFile;
	
	private String authDataProvider;
	
	private boolean compareEnabled;
	
	// --- Trace recorder (streaming trace for functional UI runs; Phase 1) ---
	private boolean enableTrace = false;
	// Q3: when to capture/keep the trace bundle: off | on | retain-on-failure | on-first-retry.
	// null/blank = legacy behaviour (enableTrace true -> on, false -> off). When set, it wins over enableTrace.
	private String traceMode;
	// Δ212: unset follows browserProtocol; an explicit cdp | bidi | hybrid overrides it for traces and route
	private String traceProtocol;
	// Q8: api/curl plugin calls from a UI script share the browser session: sync (default) | send | off.
	private String browserApiSession;
	// Q9: performance budgets for UI scripts, e.g. "lcp<2500, requests<80, jsheap<50mb" (needs a captured trace)
	private String perfBudgets;
	// Q10: passive security checks over each UI script's trace: report (default) | fail | off
	private String securityChecks;
	// M1: wait for each UI action's element to be actionable (attached, visible, enabled, stable, hit-testable).
	// null = legacy behaviour (off); new configs set it true. actionTimeout = ms per action (null/<=0 = 5000).
	private Boolean autoWait;
	private Long actionTimeout;
	// M2: ?? value assertions retry until assertTimeout ms (null/<=0 = 5000) instead of failing at once.
	// null = legacy behaviour (off); new configs set it true.
	private Boolean webFirstAssertions;
	private Long assertTimeout;
	// M3: attribute read by testid@ locators (null = data-testid); strictLocators = a semantic locator matching
	// more than one element fails and lists the candidates (null/false = first match, as before).
	private String testIdAttribute;
	private Boolean strictLocators;
	// M5: storage-state file (cookies + web storage) every UI script loads right after its browser opens, and the
	// script run once before the UI suite to produce it (its state is saved to storageState when it finishes).
	private String storageState;
	private String loginOnce;
	// H3 (Δ153): per-test browser contexts: "subtest" = every top-level subtest runs in a fresh context (own cookies,
	// storage, cache, routes, emulation, clock) in the same browser; null / "off" = the shared context, as before.
	private String browserContexts;
	// M6: scripts run once before the UI suite (after nothing else, before loginOnce) and once after it (also when
	// it failed); like loginOnce they are never run as suite scripts, and a failing globalSetup stops the run.
	private String globalSetup;
	private String globalTeardown;
	// Q8/M5: web-storage key holding a bearer token for api/curl calls from UI scripts:
	// [localStorage:|sessionStorage:]key[#json.field]; null = none
	private String browserApiStorageToken;
	// E9: extra hosts ("host" or "*.domain") browserApiStorageToken may be sent to besides the open page's site
	private String[] browserApiStorageTokenHosts;
	// E10: a subtest marked `only` is a transpile error (CI: `gatf test --forbid-only`); null/false = allowed
	private Boolean forbidOnly;
	// M9: `screenshot compare` rewrites its baselines instead of comparing (CI: `gatf test --update-snapshots`)
	private Boolean updateSnapshots;
	private boolean traceNetwork = true;
	private boolean traceConsole = true;
	private boolean traceSnapshots = true;
	private int traceMaxBodyKb = 512;
	private int traceMaxTotalMb = 64;
	private boolean traceMetrics = true;
	private int traceMetricsIntervalMs = 1000;
	private boolean traceWebVitals = true;
	private boolean traceCpu = false;
	private boolean traceCoverage = false;
	private boolean traceVideo = false;
	private int traceVideoQuality = 60;
	private int traceVideoEveryNthFrame = 2;
	// H2 (Δ146): per-action DOM snapshots: off (default) | lite (sanitized DOM, no stylesheets) | full (styled, for time-travel)
	private String traceDomSnapshots;
	// H2 (Δ146): MB the per-action snapshots may add to one trace (HTML + stylesheets); past it capture stops
	private Integer traceDomSnapshotMaxMb;
	
	private GatfTestDataConfig gatfTestDataConfig; 
	
	private Boolean enabled;
	
	private String[] testCaseHooksPaths;
	
	private boolean loadTestingEnabled;
	
	private Long loadTestingTime = 0L;
	
	private boolean distributedLoadTests;
	
	private String[] distributedNodes;
	
	@JsonIgnore
	@XmlTransient
	private Integer compareBaseUrlsNum;
	
	private Long concurrentUserRampUpTime;
	
	private Integer loadTestingReportSamples;
	
	private boolean debugEnabled;
	private boolean acceptAllCerts = true;
	
	private String[] ignoreFiles;
	
	private String[] orderedFiles;
	
	private boolean isOrderByFileName;
	
	private boolean isServerLogsApiAuthEnabled;
	
	private String serverLogsApiAuthExtractAuth;
	
	private boolean isFetchFailureLogs;
	
	private Integer repeatSuiteExecutionNum = 0;
	
	private boolean isGenerateExecutionLogs = false;
	
	private boolean isSeleniumExecutor = false;
	
	private boolean isSeleniumModuleTests = false;
	
	private String[] seleniumScripts;
	
	private String seleniumScript;
	
	private Integer seleniumScriptRetryCount = 0;
	
	private Long sessionId;
	
	private SeleniumDriverConfig[] seleniumDriverConfigs = new SeleniumDriverConfig[] {};
	
	private String seleniumLoggerPreferences;
	
    private String javaHome;
    
    private String javaVersion;
    
    private String gatfJarPath;
    
    private boolean selConcWebdriver;
    
    private String wrkPath;
    
    private String wrk2Path;
    
    private String vegetaPath;
    
    private String autocannonPath;
    
    private String wperfkPath;
    
    private String nodePath;
    
    private String perfToolContainer;
    
    private Map<String, String> extraProperties = new HashMap<String, String>();  
    
    @JsonIgnore
	@XmlTransient
	private int retryCounter = 0;
    
    private MailSimulatorConfig mailSimulator;
    
    // H1 (Δ149): opt-in AI provider (healer / planner / generator). Absent = AI not configured, no behaviour change.
    private com.gatf.ai.AiConfig ai;
    
    private HttpServerSimulatorConfig htttpServerSimulator;

	private boolean autoPauseOnElNotFound = false;

	private long waitOnWarnException = 0;

	private long waitOnFailException = 0;

	// Δ173: environment profiles (dev, staging, prod, ...): each overlays its overrides on this config when selected by
	// `gatf test --env`, GATF_ENV or defaultProfile (that order). No profiles = no change.
	private com.gatf.executor.env.EnvProfile[] profiles;
	private String defaultProfile;
	@JsonIgnore
	@XmlTransient
	private String activeProfile;
	@JsonIgnore
	@XmlTransient
	private boolean activeProfileProtected;
	@JsonIgnore
	@XmlTransient
	private boolean profilesResolved;

	// Δ169: SLO thresholds on load-engine results; absent = off
	private com.gatf.executor.perf.slo.SloConfig slo;

	// Δ170: opt-in live load-metric export (OTLP / Prometheus remote-write / InfluxDB). Absent = off.
	/** Pushes load-engine metrics while a perfConfig case runs (see LoadMetricsConfig). Absent means nothing is pushed. */
	private com.gatf.executor.perf.metrics.LoadMetricsConfig loadMetrics;

	// Δ196: elastic load workers (Docker / Kubernetes) started for a distributed load run and removed after it. Absent = none.
	/** Opt-in elastic load workers: start `count` GATF listener workers as Docker containers or a Kubernetes Job for a distributed load run, then remove them (see `ElasticWorkersConfig`). Absent = no workers are started. */
	private com.gatf.executor.distributed.elastic.ElasticWorkersConfig workers;

	// Δ187b: opt-out of value comparison for plain-path expectedNodes entries. Absent/false = compare.
	/** Set `true` to restore the old behaviour (5.0.x and earlier): a plain-path `expectedNodes` entry with an operator (`path,==,value`) only checks that the node exists and does not compare its value. Same as `-Dgatf.assert.legacyExistsOnly=true`. Absent or `false` = the value is compared. */
	private Boolean assertLegacyExistsOnly;

	// Δ212: BiDi-first browser protocol (D-3, configurable). Absent = auto.
	/** How GATF drives browser sessions: `cdp` (DevTools only, as in earlier releases: no `webSocketUrl` is asked for), `bidi` (WebDriver BiDi only; CDP-only features are skipped with one warning per run), `hybrid` (BiDi plus CDP wherever BiDi serves less), or `auto` (the default: hybrid when the session has both, BiDi only when CDP is unusable, CDP only without a BiDi socket). Unless it is `cdp`, Chrome, Edge and Firefox sessions ask for `webSocketUrl` (and `acceptInsecureCerts` when unset); a session that refuses it is retried once without it and runs on CDP only. `-Dgatf.browserProtocol` overrides it; `traceProtocol` `bidi` or `hybrid` and `-Dgatf.routeProtocol` still override it for tracing and `route`. Unknown values mean `auto`. See [CDP, BiDi and hybrid](../how-to/cdp-bidi-hybrid.md). */
	private String browserProtocol;

	public String getBaseUrl() {
		return baseUrl;
	}

	public void setBaseUrl(String baseUrl) {
		this.baseUrl = baseUrl;
	}

	public String getTestCasesBasePath() {
		return testCasesBasePath;
	}

	public void setTestCasesBasePath(String testCasesBasePath) {
		this.testCasesBasePath = testCasesBasePath;
	}

	public String getTestCaseDir() {
		return testCaseDir;
	}

	public void setTestCaseDir(String testCaseDir) {
		this.testCaseDir = testCaseDir;
	}

	public String getOutFilesBasePath() {
		return outFilesBasePath;
	}

	public void setOutFilesBasePath(String outFilesBasePath) {
		this.outFilesBasePath = outFilesBasePath;
	}

	public String getOutFilesDir() {
		return outFilesDir;
	}

	public void setOutFilesDir(String outFilesDir) {
		this.outFilesDir = outFilesDir;
	}

	public void setAuthEnabled(boolean authEnabled) {
		this.authEnabled = authEnabled;
	}

	public String getAuthUrl() {
		return authUrl;
	}

	public void setAuthUrl(String authUrl) {
		this.authUrl = authUrl;
	}

	public String getAuthExtractAuth() {
		return authExtractAuth;
	}

	public void setAuthExtractAuth(String authExtractAuth) {
		this.authExtractAuth = authExtractAuth;
	}

	public String getWsdlLocFile() {
		return wsdlLocFile;
	}

	public void setWsdlLocFile(String wsdlLocFile) {
		this.wsdlLocFile = wsdlLocFile;
	}

	public void setSoapAuthEnabled(boolean soapAuthEnabled) {
		this.soapAuthEnabled = soapAuthEnabled;
	}

	public String getSoapAuthWsdlKey() {
		return soapAuthWsdlKey;
	}

	public void setSoapAuthWsdlKey(String soapAuthWsdlKey) {
		this.soapAuthWsdlKey = soapAuthWsdlKey;
	}

	public String getSoapAuthOperation() {
		return soapAuthOperation;
	}

	public void setSoapAuthOperation(String soapAuthOperation) {
		this.soapAuthOperation = soapAuthOperation;
	}

	public String getSoapAuthExtractAuth() {
		return soapAuthExtractAuth;
	}

	public void setSoapAuthExtractAuth(String soapAuthExtractAuth) {
		this.soapAuthExtractAuth = soapAuthExtractAuth;
	}

	public Integer getNumConcurrentExecutions() {
		return numConcurrentExecutions;
	}

	public void setNumConcurrentExecutions(Integer numConcurrentExecutions) {
		this.numConcurrentExecutions = numConcurrentExecutions;
	}

	private String[] authExtractAuth_ = null;
	public String[] getAuthExtractAuthParams() {
		if(authExtractAuth!=null) {
			authExtractAuth_ = authExtractAuth.trim().split(",");
			for (int i=0;i<authExtractAuth_.length;i++) {
				authExtractAuth_[i] = authExtractAuth_[i].trim();
			}
		}
		return authExtractAuth_;
	}
	
	private String[] serverLogsApiAuthExtractAuth_ = null;
	public String[] getServerApiAuthExtractAuthParams() {
		if(serverLogsApiAuthExtractAuth!=null) {
			serverLogsApiAuthExtractAuth_ = serverLogsApiAuthExtractAuth.trim().split(",");
			for (int i=0;i<serverLogsApiAuthExtractAuth_.length;i++) {
				serverLogsApiAuthExtractAuth_[i] = serverLogsApiAuthExtractAuth_[i].trim();
			}
		}
		return serverLogsApiAuthExtractAuth_;
	}
	
	private String[] authParamsDetails_ = null;
	public String[] getAuthParamDetails() {
		if(authParamsDetails!=null) {
			authParamsDetails_ = authParamsDetails.trim().split(",");
			for (int i=0;i<authParamsDetails_.length;i++) {
				authParamsDetails_[i] = authParamsDetails_[i].trim();
			}
		}
		return authParamsDetails_;
	}
	
	private String[] soapAuthExtractAuth_ = null;
	public String[] getSoapAuthExtractAuthParams() {
		if(soapAuthExtractAuth!=null) {
			soapAuthExtractAuth_ = soapAuthExtractAuth.trim().split(",");
			for (int i=0;i<soapAuthExtractAuth_.length;i++) {
				soapAuthExtractAuth_[i] = soapAuthExtractAuth_[i].trim();
			}
		}
		return soapAuthExtractAuth_;
	}
	
	public Boolean isEnabled() {
		return enabled;
	}

	public void setEnabled(Boolean enabled) {
		this.enabled = enabled;
	}

	public boolean isAuthEnabled() {
		return authEnabled && getAuthExtractAuthParams()!=null;
	}
	
	public boolean isSoapAuthEnabled() {
		return soapAuthEnabled && getSoapAuthExtractAuthParams()!=null;
	}
	
	public boolean isSoapAuthTestCase(TestCase tcase) {
		return getSoapAuthWsdlKey()!=null && getSoapAuthOperation()!=null &&
				(getSoapAuthWsdlKey() + 
						getSoapAuthOperation()).equals(tcase.getWsdlKey()+tcase.getOperationName());
	}

	public boolean isHttpCompressionEnabled() {
		return httpCompressionEnabled;
	}

	public void setHttpCompressionEnabled(boolean httpCompressionEnabled) {
		this.httpCompressionEnabled = httpCompressionEnabled;
	}

	public Integer getHttpConnectionTimeout() {
		return httpConnectionTimeout;
	}

	public void setHttpConnectionTimeout(Integer httpConnectionTimeout) {
		this.httpConnectionTimeout = httpConnectionTimeout;
	}

	public Integer getHttpRequestTimeout() {
		return httpRequestTimeout;
	}

	public void setHttpRequestTimeout(Integer httpRequestTimeout) {
		this.httpRequestTimeout = httpRequestTimeout;
	}
	
	public Integer getConcurrentUserSimulationNum() {
		return concurrentUserSimulationNum;
	}

	public void setConcurrentUserSimulationNum(Integer concurrentUserSimulationNum) {
		this.concurrentUserSimulationNum = concurrentUserSimulationNum;
	}
	
	public GatfTestDataConfig getGatfTestDataConfig() {
		return gatfTestDataConfig;
	}

	public void setGatfTestDataConfig(GatfTestDataConfig gatfTestDataConfig) {
		this.gatfTestDataConfig = gatfTestDataConfig;
	}

	public String getTestDataConfigFile() {
		return testDataConfigFile;
	}

	public void setTestDataConfigFile(String testDataConfigFile) {
		this.testDataConfigFile = testDataConfigFile;
	}

	public String getAuthDataProvider() {
		return authDataProvider;
	}

	public void setAuthDataProvider(String authDataProvider) {
		this.authDataProvider = authDataProvider;
	}

	public Integer getCompareBaseUrlsNum() {
		return compareBaseUrlsNum;
	}

	public void setCompareBaseUrlsNum(Integer compareBaseUrlsNum) {
		this.compareBaseUrlsNum = compareBaseUrlsNum;
	}

	public boolean isCompareEnabled() {
		return compareEnabled;
	}

	public void setCompareEnabled(boolean compareEnabled) {
		this.compareEnabled = compareEnabled;
	}

	public String getAuthParamsDetails() {
		return authParamsDetails;
	}

	public void setAuthParamsDetails(String authParamsDetails) {
		this.authParamsDetails = authParamsDetails;
	}

	public String[] getTestCaseHooksPaths() {
		return testCaseHooksPaths;
	}

	public void setTestCaseHooksPaths(String[] testCaseHooksPaths) {
		this.testCaseHooksPaths = testCaseHooksPaths;
	}

	public boolean isLoadTestingEnabled() {
		return loadTestingEnabled;
	}

	public void setLoadTestingEnabled(boolean loadTestingEnabled) {
		this.loadTestingEnabled = loadTestingEnabled;
	}

	public boolean isEnableTrace() { return enableTrace; }
	public void setEnableTrace(boolean enableTrace) { this.enableTrace = enableTrace; }
	public String getTraceMode() { return traceMode; }
	public void setTraceMode(String traceMode) { this.traceMode = normalizeTraceMode(traceMode); }

	public static final String[] TRACE_MODES = { "off", "on", "retain-on-failure", "on-first-retry" };

	/** Q3: validates/normalises a traceMode value (blank -> null = legacy enableTrace). Unknown values are rejected
	 *  when the config is loaded or saved, naming the valid ones, so a typo can't silently disable tracing. */
	static String normalizeTraceMode(String v) {
		if (v == null || v.trim().isEmpty()) return null;
		String t = v.trim().toLowerCase(java.util.Locale.ROOT);
		for (String m : TRACE_MODES) {
			if (m.equals(t)) return t;
		}
		throw new IllegalArgumentException("Invalid traceMode '" + v + "' - expected one of: " + String.join(", ", TRACE_MODES));
	}

	/** Q3: the effective trace mode (traceMode if set, else enableTrace -> on, else retain-on-failure). Not a bean
	 *  property. Normalised here too, because a deserializer may write the field directly rather than through setTraceMode.
	 *  Δ163o: with neither set, a failed script now keeps its trace.zip (was: off); traceMode "off" turns tracing off. */
	public String effectiveTraceMode() {
		String m = traceMode == null ? "" : traceMode.trim().toLowerCase(java.util.Locale.ROOT);
		return !m.isEmpty() ? m : (enableTrace ? "on" : "retain-on-failure");
	}

	/** Q3: should the browser session opened in the current round start a trace? on-first-retry = only in the first
	 *  retry round (retryCounter == 2: 1 = the normal round when retries are enabled, 2 = retry round 1). */
	/**
	 * Δ163o: tracing is on only through the default (neither traceMode nor enableTrace set). Such a run traces quietly:
	 * Chromium over CDP only, no session capability change, no worker-pool protocol switch, no response bodies, and no
	 * budget / security-check enforcement (those still need traceMode or enableTrace set explicitly, as before).
	 */
	public boolean traceImplicit() {
		return (traceMode == null || traceMode.trim().isEmpty()) && !enableTrace;
	}

	public boolean captureTraceThisRun() {
		String m = effectiveTraceMode();
		if ("off".equals(m)) return false;
		if ("on-first-retry".equals(m)) return retryCounter == 2;
		return true;
	}

	/** Q3: keep (zip into the report) a captured trace for a script that {@code failed}? retain-on-failure drops
	 *  passing scripts' traces; on and on-first-retry keep everything they captured. */
	public boolean keepTrace(boolean failed) {
		return !"retain-on-failure".equals(effectiveTraceMode()) || failed;
	}
	public String getPerfBudgets() { return perfBudgets; }
	public void setPerfBudgets(String perfBudgets) {
		com.gatf.selenium.checks.PerfBudget.parse(perfBudgets);   // rejects unknown metrics / bad units at load
		this.perfBudgets = perfBudgets == null || perfBudgets.trim().isEmpty() ? null : perfBudgets.trim();
	}
	public String getSecurityChecks() { return securityChecks; }
	public void setSecurityChecks(String securityChecks) { this.securityChecks = com.gatf.selenium.checks.TraceChecks.normalizeSecurityMode(securityChecks); }
	public String getBrowserApiSession() { return browserApiSession; }
	public void setBrowserApiSession(String browserApiSession) { this.browserApiSession = SessionBridge.normalizeMode(browserApiSession); }
	public Boolean getAutoWait() { return autoWait; }
	public void setAutoWait(Boolean autoWait) { this.autoWait = autoWait; }
	public Long getActionTimeout() { return actionTimeout; }
	public void setActionTimeout(Long actionTimeout) { this.actionTimeout = actionTimeout; }
	/** M1: auto-wait on? Absent (null) keeps the legacy behaviour. Not a bean property. */
	public boolean autoWaitEnabled() { return Boolean.TRUE.equals(autoWait); }
	/** M1: per-action auto-wait budget in ms (default 5000). Not a bean property. */
	public long effectiveActionTimeoutMs() { return actionTimeout != null && actionTimeout > 0 ? actionTimeout : com.gatf.selenium.Actionability.DEFAULT_TIMEOUT_MS; }
	public Boolean getWebFirstAssertions() { return webFirstAssertions; }
	public void setWebFirstAssertions(Boolean webFirstAssertions) { this.webFirstAssertions = webFirstAssertions; }
	public Long getAssertTimeout() { return assertTimeout; }
	public void setAssertTimeout(Long assertTimeout) { this.assertTimeout = assertTimeout; }
	/** M2: retrying (web-first) assertions on? Absent (null) keeps the legacy fail-at-once behaviour. Not a bean property. */
	public boolean webFirstAssertionsEnabled() { return Boolean.TRUE.equals(webFirstAssertions); }
	/** M2: per-assertion retry budget in ms (default 5000). Not a bean property. */
	public long effectiveAssertTimeoutMs() { return assertTimeout != null && assertTimeout > 0 ? assertTimeout : com.gatf.selenium.WebFirst.DEFAULT_ASSERT_TIMEOUT_MS; }
	public String getTestIdAttribute() { return testIdAttribute; }
	public void setTestIdAttribute(String testIdAttribute) { this.testIdAttribute = testIdAttribute; }
	public Boolean getStrictLocators() { return strictLocators; }
	public void setStrictLocators(Boolean strictLocators) { this.strictLocators = strictLocators; }
	public String getStorageState() { return storageState; }
	public void setStorageState(String storageState) { this.storageState = storageState; }
	public String getLoginOnce() { return loginOnce; }
	public String getBrowserContexts() { return browserContexts; }
	public void setBrowserContexts(String browserContexts) { this.browserContexts = browserContexts; }
	/** H3: the effective context mode, "subtest", "worker" (Δ154) or "off" (unknown values are off). Not a bean property. */
	public String browserContextMode() {
		return com.gatf.selenium.context.ContextMode.of(browserContexts);
	}
	public void setLoginOnce(String loginOnce) { this.loginOnce = loginOnce; }
	public String getGlobalSetup() { return globalSetup; }
	public void setGlobalSetup(String globalSetup) { this.globalSetup = globalSetup; }
	public String getGlobalTeardown() { return globalTeardown; }
	public void setGlobalTeardown(String globalTeardown) { this.globalTeardown = globalTeardown; }
	public String getBrowserApiStorageToken() { return browserApiStorageToken; }
	public void setBrowserApiStorageToken(String browserApiStorageToken) { this.browserApiStorageToken = browserApiStorageToken; }
	public String[] getBrowserApiStorageTokenHosts() { return browserApiStorageTokenHosts; }
	public void setBrowserApiStorageTokenHosts(String[] browserApiStorageTokenHosts) { this.browserApiStorageTokenHosts = browserApiStorageTokenHosts; }
	public Boolean getForbidOnly() { return forbidOnly; }
	public void setForbidOnly(Boolean forbidOnly) { this.forbidOnly = forbidOnly; }
	public Boolean getUpdateSnapshots() { return updateSnapshots; }
	public void setUpdateSnapshots(Boolean updateSnapshots) { this.updateSnapshots = updateSnapshots; }
	/** M3: strict semantic locators on? Not a bean property. */
	public boolean strictLocatorsEnabled() { return Boolean.TRUE.equals(strictLocators); }
	public String getTraceProtocol() { return traceProtocol; }
	public void setTraceProtocol(String traceProtocol) { this.traceProtocol = traceProtocol; }
	public boolean isTraceNetwork() { return traceNetwork; }
	public void setTraceNetwork(boolean traceNetwork) { this.traceNetwork = traceNetwork; }
	public boolean isTraceConsole() { return traceConsole; }
	public void setTraceConsole(boolean traceConsole) { this.traceConsole = traceConsole; }
	public String getTraceDomSnapshots() { return traceDomSnapshots; }
	public void setTraceDomSnapshots(String traceDomSnapshots) { this.traceDomSnapshots = traceDomSnapshots; }
	public Integer getTraceDomSnapshotMaxMb() { return traceDomSnapshotMaxMb; }
	public void setTraceDomSnapshotMaxMb(Integer traceDomSnapshotMaxMb) { this.traceDomSnapshotMaxMb = traceDomSnapshotMaxMb; }
	public boolean isTraceSnapshots() { return traceSnapshots; }
	public void setTraceSnapshots(boolean traceSnapshots) { this.traceSnapshots = traceSnapshots; }
	public int getTraceMaxBodyKb() { return traceMaxBodyKb; }
	public void setTraceMaxBodyKb(int traceMaxBodyKb) { this.traceMaxBodyKb = traceMaxBodyKb; }
	public int getTraceMaxTotalMb() { return traceMaxTotalMb; }
	public void setTraceMaxTotalMb(int traceMaxTotalMb) { this.traceMaxTotalMb = traceMaxTotalMb; }
	public boolean isTraceMetrics() { return traceMetrics; }
	public void setTraceMetrics(boolean traceMetrics) { this.traceMetrics = traceMetrics; }
	public int getTraceMetricsIntervalMs() { return traceMetricsIntervalMs; }
	public void setTraceMetricsIntervalMs(int traceMetricsIntervalMs) { this.traceMetricsIntervalMs = traceMetricsIntervalMs; }
	public boolean isTraceWebVitals() { return traceWebVitals; }
	public void setTraceWebVitals(boolean traceWebVitals) { this.traceWebVitals = traceWebVitals; }
	public boolean isTraceCpu() { return traceCpu; }
	public void setTraceCpu(boolean traceCpu) { this.traceCpu = traceCpu; }
	public boolean isTraceCoverage() { return traceCoverage; }
	public void setTraceCoverage(boolean traceCoverage) { this.traceCoverage = traceCoverage; }
	public boolean isTraceVideo() { return traceVideo; }
	public void setTraceVideo(boolean traceVideo) { this.traceVideo = traceVideo; }
	public int getTraceVideoQuality() { return traceVideoQuality; }
	public void setTraceVideoQuality(int traceVideoQuality) { this.traceVideoQuality = traceVideoQuality; }
	public int getTraceVideoEveryNthFrame() { return traceVideoEveryNthFrame; }
	public void setTraceVideoEveryNthFrame(int traceVideoEveryNthFrame) { this.traceVideoEveryNthFrame = traceVideoEveryNthFrame; }

	public boolean isFetchFailureLogs() {
		return isFetchFailureLogs;
	}

	public void setFetchFailureLogs(boolean isFetchFailureLogs) {
		this.isFetchFailureLogs = isFetchFailureLogs;
	}

	public Long getLoadTestingTime() {
		return loadTestingTime;
	}

	public void setLoadTestingTime(Long loadTestingTime) {
		this.loadTestingTime = loadTestingTime;
	}

	public boolean isDistributedLoadTests() {
		return distributedLoadTests;
	}

	public void setDistributedLoadTests(boolean distributedLoadTests) {
		this.distributedLoadTests = distributedLoadTests;
	}

	public String[] getDistributedNodes() {
		return distributedNodes;
	}

	public void setDistributedNodes(String[] distributedNodes) {
		this.distributedNodes = distributedNodes;
	}

	public Long getConcurrentUserRampUpTime() {
		return concurrentUserRampUpTime;
	}

	public void setConcurrentUserRampUpTime(Long concurrentUserRampUpTime) {
		this.concurrentUserRampUpTime = concurrentUserRampUpTime;
	}

	public Integer getLoadTestingReportSamples() {
		return loadTestingReportSamples;
	}

	public void setLoadTestingReportSamples(Integer loadTestingReportSamples) {
		this.loadTestingReportSamples = loadTestingReportSamples;
	}

	public boolean isDebugEnabled() {
		return debugEnabled;
	}

	public void setDebugEnabled(boolean debugEnabled) {
		this.debugEnabled = debugEnabled;
	}

	// When false (default) GATF verifies TLS certificates and hostnames of the systems under
	// test; set true (or -Dgatf.acceptAllCerts=true) only to allow self-signed/invalid certs.
	public boolean isAcceptAllCerts() {
		return acceptAllCerts;
	}

	public void setAcceptAllCerts(boolean acceptAllCerts) {
		this.acceptAllCerts = acceptAllCerts;
	}

	public String[] getIgnoreFiles() {
		return ignoreFiles;
	}

	public void setIgnoreFiles(String[] ignoreFiles) {
		this.ignoreFiles = ignoreFiles;
	}

	public String[] getOrderedFiles() {
		return orderedFiles;
	}

	public void setOrderedFiles(String[] orderedFiles) {
		this.orderedFiles = orderedFiles;
	}

	public boolean isOrderByFileName() {
		return isOrderByFileName;
	}

	public void setOrderByFileName(boolean isOrderByFileName) {
		this.isOrderByFileName = isOrderByFileName;
	}

	public boolean isServerLogsApiAuthEnabled() {
		return isServerLogsApiAuthEnabled;
	}

	public void setServerLogsApiAuthEnabled(boolean isServerLogsApiAuthEnabled) {
		this.isServerLogsApiAuthEnabled = isServerLogsApiAuthEnabled;
	}

	public String getServerLogsApiAuthExtractAuth() {
		return serverLogsApiAuthExtractAuth;
	}

	public void setServerLogsApiAuthExtractAuth(String serverLogsApiAuthExtractAuth) {
		this.serverLogsApiAuthExtractAuth = serverLogsApiAuthExtractAuth;
	}

	public Integer getRepeatSuiteExecutionNum() {
		return repeatSuiteExecutionNum;
	}

	public void setRepeatSuiteExecutionNum(Integer repeatSuiteExecutionNum) {
		this.repeatSuiteExecutionNum = repeatSuiteExecutionNum;
	}

	public boolean isGenerateExecutionLogs() {
		return isGenerateExecutionLogs;
	}

	public void setGenerateExecutionLogs(boolean isGenerateExecutionLogs) {
		this.isGenerateExecutionLogs = isGenerateExecutionLogs;
	}

	public boolean isSeleniumExecutor() {
		return isSeleniumExecutor;
	}

	public void setSeleniumExecutor(boolean isSeleniumExecutor) {
		this.isSeleniumExecutor = isSeleniumExecutor;
	}

	public boolean isSeleniumModuleTests() {
		return isSeleniumModuleTests;
	}

	public void setSeleniumModuleTests(boolean isSeleniumModuleTests) {
		this.isSeleniumModuleTests = isSeleniumModuleTests;
	}

	public String[] getSeleniumScripts() {
		return seleniumScripts;
	}

	public void setSeleniumScripts(String[] seleniumScripts) {
		this.seleniumScripts = seleniumScripts;
	}

	public String getSeleniumScript() {
		return seleniumScript;
	}

	public void setSeleniumScript(String seleniumScript) {
		this.seleniumScript = seleniumScript;
	}

	public Integer getSeleniumScriptRetryCount() {
		return seleniumScriptRetryCount;
	}

	public void setSeleniumScriptRetryCount(Integer seleniumScriptRetryCount) {
		this.seleniumScriptRetryCount = seleniumScriptRetryCount;
	}

	public Long getSessionId() {
		return sessionId;
	}

	public void setSessionId(Long sessionId) {
		this.sessionId = sessionId;
	}

	public SeleniumDriverConfig[] getSeleniumDriverConfigs() {
		return seleniumDriverConfigs;
	}

	public void setSeleniumDriverConfigs(SeleniumDriverConfig[] seleniumDriverConfigs) {
		this.seleniumDriverConfigs = seleniumDriverConfigs;
	}
	
	public Map<String, SeleniumDriverConfig> getSelDriverConfigMap() {
	    Map<String, SeleniumDriverConfig> mp = new HashMap<String, SeleniumDriverConfig>();
	    for (SeleniumDriverConfig sc : seleniumDriverConfigs)
        {
            if(!mp.containsKey(sc.getDriverName()) && sc.getName().matches("chrome|firefox|ie|opera|edge|safari|appium-android|appium-ios|appium-windows|appium-mac2|selendroid|ios-driver"))
            {
                mp.put(sc.getName(), sc);
            }
        }
	    return mp;
	}
	
	public String getSeleniumLoggerPreferences()
    {
        return seleniumLoggerPreferences;
    }

    public void setSeleniumLoggerPreferences(String seleniumLoggerPreferences)
    {
        this.seleniumLoggerPreferences = seleniumLoggerPreferences;
    }

    public boolean isValidSeleniumRequest() {
		return isSeleniumExecutor /*&& 
		        seleniumDriverConfigs!=null && seleniumDriverConfigs.length>0 &&
		        StringUtils.isNotEmpty(seleniumDriverConfigs[0].getName()) && StringUtils.isNotEmpty(seleniumDriverConfigs[0].getPath())*/;
	}

	public String getJavaHome()
    {
        return javaHome;
    }

    public void setJavaHome(String javaHome)
    {
        this.javaHome = javaHome;
    }

    public String getJavaVersion() {
        return javaVersion;
    }

    public void setJavaVersion(String javaVersion) {
        this.javaVersion = javaVersion;
    }

    public String getGatfJarPath() {
        return gatfJarPath;
    }

    public void setGatfJarPath(String gatfJarPath) {
        this.gatfJarPath = gatfJarPath;
    }

    public boolean isSelConcWebdriver() {
		return selConcWebdriver;
	}

	public void setSelConcWebdriver(boolean selConcWebdriver) {
		this.selConcWebdriver = selConcWebdriver;
	}

	public String getWrkPath() {
		return wrkPath;
	}

	public void setWrkPath(String wrkPath) {
		this.wrkPath = wrkPath;
	}

	public String getWrk2Path() {
		return wrk2Path;
	}

	public void setWrk2Path(String wrk2Path) {
		this.wrk2Path = wrk2Path;
	}

	public String getVegetaPath() {
		return vegetaPath;
	}

	public void setVegetaPath(String vegetaPath) {
		this.vegetaPath = vegetaPath;
	}

	public String getAutocannonPath() {
		return autocannonPath;
	}

	public void setAutocannonPath(String autocannonPath) {
		this.autocannonPath = autocannonPath;
	}

	/** M13: host path to the wperfk binary (github.com/sumeetchhetri/wperfk); else the tools cache, else PATH. */
	public String getWperfkPath() {
		return wperfkPath;
	}

	public void setWperfkPath(String wperfkPath) {
		this.wperfkPath = wperfkPath;
	}

	/** Host path to the node binary used for autocannon (else PATH, else a portable download). */
	public String getNodePath() {
		return nodePath;
	}

	public void setNodePath(String nodePath) {
		this.nodePath = nodePath;
	}

	/** Container that wrk/wrk2 run in via `docker exec` (default gatf-loadgen; env GATF_PERF_CONTAINER). */
	public String getPerfToolContainer() {
		return perfToolContainer;
	}

	public void setPerfToolContainer(String perfToolContainer) {
		this.perfToolContainer = perfToolContainer;
	}

	public Map<String, String> getExtraProperties() {
		return extraProperties;
	}

	public void setExtraProperties(Map<String, String> extraProperties) {
		this.extraProperties = extraProperties;
	}

	public int getRetryCounter() {
		return retryCounter;
	}

	public void setRetryCounter(int retryCounter) {
		this.retryCounter = retryCounter;
	}

	public MailSimulatorConfig getMailSimulator() {
		return mailSimulator;
	}

	public void setMailSimulator(MailSimulatorConfig mailSimulator) {
		this.mailSimulator = mailSimulator;
	}

	public com.gatf.ai.AiConfig getAi() { return ai; }
	public void setAi(com.gatf.ai.AiConfig ai) { this.ai = ai; }

	public HttpServerSimulatorConfig getHtttpServerSimulator() {
		return htttpServerSimulator;
	}

	public void setHtttpServerSimulator(HttpServerSimulatorConfig htttpServerSimulator) {
		this.htttpServerSimulator = htttpServerSimulator;
	}
	
	public boolean isAutoPauseOnElNotFound() {
		return autoPauseOnElNotFound;
	}

	public void setAutoPauseOnElNotFound(boolean autoPauseOnElNotFound) {
		this.autoPauseOnElNotFound = autoPauseOnElNotFound;
	}

	public long getWaitOnWarnException() {
		return waitOnWarnException;
	}

	public void setWaitOnWarnException(long waitOnWarnException) {
		this.waitOnWarnException = waitOnWarnException;
	}

	public long getWaitOnFailException() {
		return waitOnFailException;
	}

	public void setWaitOnFailException(long waitOnFailException) {
		this.waitOnFailException = waitOnFailException;
	}

	public void validate()
	{
		if(getTestCaseDir()!=null) {
			GatfAssert.assertTrue("Testcase directory name is blank...", 
					getTestCaseDir()!=null && !getTestCaseDir().trim().isEmpty());
		}
		
		if(isAuthEnabled()) {
			GatfAssert.assertTrue("Invalid auth extract params", getAuthExtractAuthParams().length==4);
			GatfAssert.assertTrue("Invalid auth extract token name", !getAuthExtractAuthParams()[0].isEmpty());
			GatfAssert.assertTrue("Invalid auth extract mode specified, should be one of (xml,json,header,plain,cookie)", 
					getAuthExtractAuthParams()[1].equalsIgnoreCase("json") ||
					getAuthExtractAuthParams()[1].equalsIgnoreCase("xml") ||
					getAuthExtractAuthParams()[1].equalsIgnoreCase("header") ||
					getAuthExtractAuthParams()[1].equalsIgnoreCase("plain") ||
					getAuthExtractAuthParams()[1].equalsIgnoreCase("cookie"));
			GatfAssert.assertTrue("Invalid auth name specified", !getAuthExtractAuthParams()[2].isEmpty());
			GatfAssert.assertTrue("Invalid auth mode specified, should be one of (queryparam,header,cookie)", 
					getAuthExtractAuthParams()[3].equalsIgnoreCase("queryparam") ||
					getAuthExtractAuthParams()[3].equalsIgnoreCase("cookie") ||
					getAuthExtractAuthParams()[3].equalsIgnoreCase("header"));
			GatfAssert.assertTrue("Invalid auth url", getAuthUrl()!=null && !getAuthUrl().isEmpty());
			
			GatfAssert.assertNotNull("Invalid auth param details",getAuthParamsDetails());
			GatfAssert.assertTrue("Invalid auth param details", getAuthParamDetails().length==4);
			GatfAssert.assertTrue("Invalid auth user param name", !getAuthParamDetails()[0].isEmpty());
			GatfAssert.assertTrue("Invalid auth user param name mode specified, should be one of (header,postparam,queryparam)", 
					getAuthParamDetails()[1].equalsIgnoreCase("header") ||
					getAuthParamDetails()[1].equalsIgnoreCase("postparam") ||
					getAuthParamDetails()[1].equalsIgnoreCase("queryparam") ||
					getAuthParamDetails()[1].equalsIgnoreCase("content"));
			GatfAssert.assertTrue("Invalid auth password param name", !getAuthParamDetails()[2].isEmpty());
			GatfAssert.assertTrue("Invalid auth password param name mode specified, should be one of (header,queryparam,header)", 
					getAuthParamDetails()[3].equalsIgnoreCase("queryparam") ||
					getAuthParamDetails()[3].equalsIgnoreCase("postparam") ||
					getAuthParamDetails()[3].equalsIgnoreCase("header") ||
					getAuthParamDetails()[3].equalsIgnoreCase("content"));
		}
		
		if(isSoapAuthEnabled()) {
			GatfAssert.assertTrue("Invalid auth soap wsdl key", getSoapAuthWsdlKey()!=null && !getSoapAuthWsdlKey().isEmpty());
			GatfAssert.assertTrue("Invalid auth soap wsdl operation", getSoapAuthOperation()!=null && !getSoapAuthOperation().isEmpty());
			
			GatfAssert.assertTrue("Invalid auth soap extract params", getSoapAuthExtractAuthParams().length==3);
			GatfAssert.assertTrue("Invalid auth soap extract token name", !getSoapAuthExtractAuthParams()[0].isEmpty());
			GatfAssert.assertTrue("Invalid auth soap name specified", !getSoapAuthExtractAuthParams()[1].isEmpty());
			GatfAssert.assertTrue("Invalid auth soap name", !getSoapAuthExtractAuthParams()[2].isEmpty());
			GatfAssert.assertTrue("Invalid auth soap name", getSoapAuthExtractAuthParams()[2].equalsIgnoreCase("queryparam"));
		}
	}

	// Δ173: environment profiles
	public com.gatf.executor.env.EnvProfile[] getProfiles() {
		return profiles;
	}

	public void setProfiles(com.gatf.executor.env.EnvProfile[] profiles) {
		this.profiles = profiles;
	}

	public String getDefaultProfile() {
		return defaultProfile;
	}

	public void setDefaultProfile(String defaultProfile) {
		this.defaultProfile = defaultProfile;
	}

	/** Δ173: the profile overlaid on this config for the run (null = none); set by EnvProfiles.apply. */
	public String getActiveProfile() {
		return activeProfile;
	}

	public void setActiveProfile(String activeProfile) {
		this.activeProfile = activeProfile;
	}

	public boolean isActiveProfileProtected() {
		return activeProfileProtected;
	}

	public void setActiveProfileProtected(boolean activeProfileProtected) {
		this.activeProfileProtected = activeProfileProtected;
	}

	public boolean isProfilesResolved() {
		return profilesResolved;
	}

	public void setProfilesResolved(boolean profilesResolved) {
		this.profilesResolved = profilesResolved;
	}

	// Δ169
	public com.gatf.executor.perf.slo.SloConfig getSlo() {
		return slo;
	}

	public void setSlo(com.gatf.executor.perf.slo.SloConfig slo) {
		this.slo = slo;
	}

	// Δ170
	public com.gatf.executor.perf.metrics.LoadMetricsConfig getLoadMetrics() {
		return loadMetrics;
	}

	public void setLoadMetrics(com.gatf.executor.perf.metrics.LoadMetricsConfig loadMetrics) {
		this.loadMetrics = loadMetrics;
	}

	// Δ196
	public com.gatf.executor.distributed.elastic.ElasticWorkersConfig getWorkers() {
		return workers;
	}

	public void setWorkers(com.gatf.executor.distributed.elastic.ElasticWorkersConfig workers) {
		this.workers = workers;
	}

	// Δ187b
	public Boolean getAssertLegacyExistsOnly() {
		return assertLegacyExistsOnly;
	}

	public void setAssertLegacyExistsOnly(Boolean assertLegacyExistsOnly) {
		this.assertLegacyExistsOnly = assertLegacyExistsOnly;
	}

	// Δ212
	public String getBrowserProtocol() {
		return browserProtocol;
	}

	public void setBrowserProtocol(String browserProtocol) {
		this.browserProtocol = browserProtocol;
	}
}
