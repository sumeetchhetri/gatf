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
 package com.gatf.ui;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import javax.ws.rs.core.MediaType;

import org.apache.commons.codec.binary.Base64;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import com.gatf.ui.http.Method;
import com.gatf.ui.http.GatfHttpHandler;
import com.gatf.ui.http.GatfHttpServer;
import com.gatf.ui.http.GatfServerOptions;
import com.gatf.ui.http.GatfRequest;
import com.gatf.ui.http.GatfResponse;
import com.gatf.ui.http.HttpStatus;

import com.gatf.GatfPlugin;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.report.ReportHandler;
import com.gatf.generator.core.GatfConfiguration;
import com.gatf.generator.core.GatfTestGeneratorUtil;
import com.gatf.selenium.GatfSelCodeParseError;
import com.gatf.selenium.SeleniumDriverConfig;
import com.gatf.selenium.SeleniumTest.GatfRunTimeError;
import com.gatf.selenium.SeleniumTest.GatfRunTimeErrors;


/**
 * @author Sumeet Chhetri
 *
 */
public class GatfConfigToolUtil implements GatfConfigToolMojoInt {

	protected String rootDir;
	
	private String ipAddress;
	
	private int port;
	
	private AcceptanceTestContext context = null;
	
	private TestCase authTestCase = null;
	
	protected static Properties authSrc = new Properties();
	
	private int sessionTimeoutMs = 30 * 60 * 1000;

	private static Map<String, Long> authTokens = new ConcurrentHashMap<>();

	// Δ188: anonymous mode on a non-loopback bind (or GATF_UI_TOKEN) requires this token on every ui/* call
	static volatile String accessToken = null;
	
	public GatfConfigToolUtil() {
	}
	
	public boolean isAuthenticated(GatfRequest request) {
		// Δ188: the token may also come in the X-Gatf-Token header (keeps it out of URLs and access logs)
		String token = request.getParameter("token");
		if(StringUtils.isBlank(token)) token = request.getHeader(UiSecurity.TOKEN_HEADER);
		return tokenOk(token);
	}

	/** Δ188: the token rule shared by every ui/* handler and the debugger socket. */
	public static boolean tokenOk(String token) {
		if(authSrc!=null) {
			if(StringUtils.isNotBlank(token) && authTokens!=null && authTokens.containsKey(token)) {
				authTokens.put(token, System.currentTimeMillis());
				return true;
			}
			return false;
		}
		if(accessToken!=null) {
			return UiSecurity.constantTimeEquals(accessToken, token);
		}
		return true;
	}
	
	public static String authenticate(GatfRequest request, GatfResponse response) {
		if(authSrc!=null) {
			response.setStatus(HttpStatus.UNAUTHORIZED_401);
			if(request.getMethod().equals(Method.POST) ) {
				String un = request.getParameter("username");
				String pwd = request.getParameter("password");
				if(StringUtils.isNotBlank(un) && StringUtils.isNotBlank(pwd)) {
					// Δ188: compare even for an unknown user, so the time taken does not reveal which names exist
					boolean known = authSrc.containsKey(un);
					boolean match = UiSecurity.constantTimeEquals(known ? authSrc.get(un).toString() : "\u0000unknown-user", pwd);
					if(known && match) {
						try {
							String token = UiSecurity.newToken();
							String tkjson = "{\"token\": \""+token+"\"}";
							authTokens.put(token, System.currentTimeMillis());
							response.setContentType(MediaType.APPLICATION_JSON + "; charset=utf-8");
				            response.setContentLength(tkjson.getBytes("UTF-8").length);
				            response.getWriter().write(tkjson);
				            response.setStatus(HttpStatus.OK_200);
						} catch (Exception e) {
						}
					}
				}
			}
		}
		return null;
	}

	public void execute() throws Exception {
		GatfHttpServer server = GatfHttpServer.create(serverOptions(ipAddress, port));   // Δ220: Jetty 12 behind com.gatf.ui.http

		
		try {
			authSrc.load(new FileInputStream("auth.props"));
			if(authSrc.containsKey("session.timeout")) {
				try {
					sessionTimeoutMs = Integer.parseInt(authSrc.get("session.timeout").toString());
				} catch (Exception e) {
				}
				authSrc.remove("session.timeout");
			}
			if(authSrc.size()==0) {
				authSrc = null;
				authTokens = null;
			}
		} catch (IOException e) {
			authSrc = null;
			authTokens = null;
		}
		
		if(authSrc!=null) {
			System.out.println("===============Authentication source file available, Running in authenticated mode===============");
		} else {
			System.out.println("===============Running in anonymous mode===============");
		}
		configureUiSecurity(ipAddress, port, authSrc==null);
        
        final GatfConfigToolUtil mojo = this;
        
        createConfigFileIfNotExists(mojo, true, null);
        
        createConfigFileIfNotExists(mojo, false, null);
        
        createServerApiAndIssueTrackingApiFilesIfNotExists(mojo);
        
        ReportHandler.MY_URL = server.getScheme() + "://localhost:" + port;
        
        handleRootContext(server, mojo);

        // Phase 3: embedded React shell + Trace Viewer, served at /app (the legacy config-tool at
        // "/" now 302-redirects here). The Vite build is packaged under gatf-viewer/ and
        // extracted here; a plain static handler serves it. The config-tool is retired.
        final String viewerDir = rootDir + File.separator + "app";
        try {
            WorkflowContextHandler.copyResourcesToDirectory("gatf-viewer", viewerDir);
        } catch (Exception e) {
        }
        if(new File(viewerDir, "index.html").exists()) {
            CacheLessStaticHttpHandler spaHandler = new CacheLessStaticHttpHandler(false, viewerDir);
            spaHandler.redirectBarePrefix();   // Δ240b: /app -> 301 /app/ (query kept)
            server.addHttpHandler(spaHandler, "/app");
        }
        
        Function<String, GatfPlugin> f = new Function<String, GatfPlugin>() {
			@Override
			public GatfPlugin apply(String type) {
				GatfPlugin gp = null;
				if(type.startsWith("executor"))
				{
					gp = new GatfTestCaseExecutorUtil();
				}
				else
				{
					gp = new GatfTestGeneratorUtil();
				}
				return gp;
			}
		};
		
        server.addHttpHandler(new GatfConfigurationHandler(mojo, f), "/configure");
        
        GatfReportsHandler repHandler = new GatfReportsHandler(mojo, f);
        server.addHttpHandler(repHandler, "/reports");
        
        server.addHttpHandler(new GatfMiscHandler(mojo), "/misc");
        
        server.addHttpHandler(new GatfTestCaseFilesHandler(mojo), "/testcasefiles");
        
        server.addHttpHandler(new GatfTestCaseHandler(mojo), "/testcases");
		
        server.addHttpHandler(new GatfPluginExecutionHandler(mojo, f), "/execute");
        
        server.addHttpHandler(new GatfProfileHandler(mojo, f), "/profile");

        // Phase 3.x: read-only JSON API backing the React shell at /app (reports/config/test-files).
        // Additive — no existing handler is touched, and it performs no writes.
        server.addHttpHandler(new GatfApiHandler(mojo), "/api");

        // Phase 11 — Playwright/JMeter test importer (preview + save into the test-case dir)
        server.addHttpHandler(new GatfImportHandler(mojo), "/import");

        // Phase 11 — record mode: infer a test case from live user actions in a visible local Chrome
        server.addHttpHandler(new GatfRecordHandler(mojo), "/record");
        server.addHttpHandler(new GatfCrawlHandler(mojo), "/crawl");

        // Δ197: schedules + triggers. Opt-in: nothing runs unless gatf-schedules.json exists in the server root.
        com.gatf.schedule.ScheduleService schedules = com.gatf.schedule.ScheduleService.start(new File(mojo.getRootDir()),
                new ScheduleRunLauncher(mojo, f), System.out::println);
        server.addHttpHandler(new GatfScheduleHandler(mojo, schedules), "/schedules");
        server.addHttpHandler(new GatfTriggerHandler(schedules), "/trigger");
        // Δ198: notifications (email, Slack, Teams, webhook) when a scheduled run ends. Opt-in: gatf-notify.json in the server root.
        com.gatf.notify.NotifyService.attach(schedules.scheduler(), new File(mojo.getRootDir()), new ScheduleRunDetails(mojo), System.out::println);

        // Δ201: data-source panel (list, test connection, read-only query console); guarded below like the rest
        server.addHttpHandler(new GatfDataSourceHandler(mojo), "/datasources");
        // Δ195: live load view feed (SSE from the Δ170 metric stream); guarded by UiGuard.guardAll below.
        server.addHttpHandler(new GatfLoadLiveHandler(mojo), "/loadlive");

        // WebSocket push channel for the debugger (delta-041): mount /gatfjdb before start(). The SSE stream
        // (/reports?action=debugStream) stays as the client fallback, so a WS init failure degrades gracefully.
        try {
            server.addWebSocket("/gatfjdb", new GatfDebugWebSocket());
        } catch (Throwable wsErr) {
            System.out.println("WebSocket debug channel unavailable (SSE fallback active): " + wsErr);
        }
		
		Runnable stopServer = ServerShutdown.install(server, schedules);   // Δ204: graceful stop on SIGTERM or gatf.ctrl removal
		try {
		    UiGuard.guardAll(server.routes());   // Δ188: Host/Origin rules on every handler
		    server.start();
		    if(!"http".equals(server.getScheme())) {
		        System.out.println("TLS on (GATF_UI_TLS_KEYSTORE): https://" + ipAddress + ":" + port + "/app/ (HTTP/2 by ALPN, HTTP/1.1 fallback)");
		    }
		    new File("gatf.ctrl").createNewFile();
		    while(new File("gatf.ctrl").exists()) {
				Thread.sleep(10000);
				repHandler.clearInactiveDebugSessions();
				
				if(authTokens!=null) {
					Set<String> rkeys = new HashSet<>();
					authTokens.forEach((k, v) -> {
						if(System.currentTimeMillis()-v>=sessionTimeoutMs) {
							rkeys.add(k);
						}
					});
					for (String k : rkeys) {
						authTokens.remove(k);
					}
				}
		    }
		} catch (Exception e) {
		    System.err.println(e);
		} finally {
		    stopServer.run();   // Δ204: the loop ended (gatf.ctrl removed, or an error): stop instead of leaving the listener up
		}
	}

    // Δ188: bind policy (Host/Origin/CORS) and, for anonymous mode off loopback, a required access token.
    static void configureUiSecurity(String bindHost, int port, boolean anonymous) {
        UiGuard.setPolicy(UiSecurity.Policy.forBind(bindHost, envOrProp("GATF_UI_ALLOWED_HOSTS", "gatf.ui.allowedHosts"),
                envOrProp("GATF_UI_CORS_ORIGINS", "gatf.ui.corsOrigins"), envOrProp("cors.enabled", "cors.enabled")));
        if(UiGuard.getPolicy().corsAllowsAnyOrigin()) {
            System.out.println("WARNING: GATF_UI_CORS_ORIGINS=* lets any website call this server; see docs/security.md");
        }
        accessToken = null;
        if(!anonymous) return;
        String fixed = envOrProp("GATF_UI_TOKEN", "gatf.ui.token");
        if(StringUtils.isNotBlank(fixed)) {
            accessToken = fixed.trim();
            System.out.println("Access token required (from GATF_UI_TOKEN): open /app/?token=<your token>");
        } else if(!UiSecurity.isLoopbackHost(bindHost) && "true".equalsIgnoreCase(envOrProp("GATF_UI_ALLOW_ANONYMOUS", "gatf.ui.allowAnonymous"))) {
            // no token at all: keep DNS rebinding out by accepting only IP-literal, loopback or allow-listed Host names
            UiGuard.setPolicy(UiGuard.getPolicy().withHostRuleForIpLiterals());
            System.out.println("WARNING: GATF_UI_ALLOW_ANONYMOUS=true: anyone who can reach " + bindHost + ":" + port + " can run code here");
        } else if(!UiSecurity.isLoopbackHost(bindHost)) {
            accessToken = UiSecurity.newToken();
            File tf = new File(System.getProperty("user.home"), ".gatf" + File.separator + "ui-token");
            try {
                UiTokenFile.write(tf, accessToken);
                System.out.println("Bound to " + bindHost + " without auth.props: an access token is required. Open http://<this-host>:" + port
                        + "/app/?token=<token> with the token in " + tf.getAbsolutePath() + " (or set GATF_UI_TOKEN)");
            } catch (IOException e) {
                throw new RuntimeException("Cannot write the UI access token to " + tf + "; set GATF_UI_TOKEN or add auth.props", e);
            }
        }
    }

    /**
     * Δ220: how the UI server listens. TLS (HTTP/1.1 + h2 by ALPN) is opt-in: {@code GATF_UI_TLS_KEYSTORE} (or
     * {@code -Dgatf.ui.tls.keystore}) names a PKCS12/JKS keystore, {@code GATF_UI_TLS_KEYSTORE_PASSWORD} (environment only:
     * a secret never goes on the command line) unlocks it, {@code GATF_UI_TLS_KEYSTORE_TYPE} overrides the type. Without
     * it the server speaks HTTP/1.1 and h2c on the one port, as before plus HTTP/2.
     */
    static GatfServerOptions serverOptions(String host, int port) {
        return serverOptions(host, port, envOrProp("GATF_UI_TLS_KEYSTORE", "gatf.ui.tls.keystore"),
                System.getenv("GATF_UI_TLS_KEYSTORE_PASSWORD"), envOrProp("GATF_UI_TLS_KEYSTORE_TYPE", "gatf.ui.tls.keystoreType"));
    }

    static GatfServerOptions serverOptions(String host, int port, String keystore, String password, String type) {
        GatfServerOptions o = GatfServerOptions.of(host, port);
        if(StringUtils.isBlank(keystore)) return o;
        if(!new File(keystore.trim()).isFile()) {
            throw new IllegalArgumentException("GATF_UI_TLS_KEYSTORE: no such file: " + keystore.trim());
        }
        return o.withTls(keystore.trim(), password == null ? new char[0] : password.toCharArray(), type);
    }

    private static String envOrProp(String env, String prop) {
        String v = System.getProperty(prop);
        return v != null ? v : System.getenv(env);
    }

    protected static void createServerApiAndIssueTrackingApiFilesIfNotExists(GatfConfigToolMojoInt mojo) {
		String[] configFiles = {AcceptanceTestContext.GATF_SERVER_LOGS_API_FILE_NM, "gatf-issuetracking-api-int.xml"};
		for (String fileNm : configFiles) {
			if(!new File(mojo.getRootDir(), fileNm).exists())
	        {
	        	try {
	        		File loggingApiFile = new File(mojo.getRootDir(), fileNm);
					loggingApiFile.createNewFile();
		        	BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(loggingApiFile));
					bos.write("<TestCases></TestCases>".getBytes());
					bos.close();
				} catch (IOException e) {
					e.printStackTrace();
				}
	        }
		}
	}

    protected static void handleRootContext(GatfHttpServer server, final GatfConfigToolMojoInt mojo) {
		server.addHttpHandler(
		    new GatfHttpHandler() {
		        public void service(GatfRequest request, GatfResponse response) throws Exception {
		        	response.setStatus(302); response.setHeader("Location", "/app/");
		        }
		    }, "/");
		
		server.addHttpHandler(new GatfProjectZipHandler(mojo), "/projectZip");
		server.addHttpHandler(new GatfHttpHandler() {
			@Override
			public void service(GatfRequest request, GatfResponse response) throws Exception {
				authenticate(request, response);
			}
		}, "/login");
	}

    protected static void sanitizeAndSaveGatfConfig(GatfExecutorConfig gatfConfig, GatfConfigToolMojoInt mojo, boolean isChanged) throws IOException
	{
		sanitizeAndSaveGatfConfig(gatfConfig, mojo, isChanged, new File(mojo.getRootDir(), "gatf-config.json"));
	}

    protected static void sanitizeAndSaveGatfConfig(GatfExecutorConfig gatfConfig, GatfConfigToolMojoInt mojo, boolean isChanged, File targetFile) throws IOException
	{
		sanitizeGatfConfig(gatfConfig, mojo, isChanged, targetFile, true);
	}

	// Δ240c: loading a project (GET /configure, every handler that reads the config) sanitizes IN MEMORY only;
	// the file is written only by an explicit Save (POST /configure) or when a brand-new config is created.
	protected static void sanitizeGatfConfigInMemory(GatfExecutorConfig gatfConfig, GatfConfigToolMojoInt mojo) throws IOException
	{
		sanitizeGatfConfig(gatfConfig, mojo, false, null, false);
	}

    private static void sanitizeGatfConfig(GatfExecutorConfig gatfConfig, GatfConfigToolMojoInt mojo, boolean isChanged, File targetFile, boolean persist) throws IOException
	{
		// Base paths default to the server root IN MEMORY only: persisting them pinned this machine's absolute
		// path into the project's config, so a copied/cloned project kept using the original checkout.
		if(gatfConfig.getTestCasesBasePath()==null) {
			gatfConfig.setTestCasesBasePath(mojo.getRootDir());
		} else {
			if(gatfConfig.getTestCasesBasePath().trim().equals(".") || !new File(gatfConfig.getTestCasesBasePath()).exists()) {
				throw new RuntimeException("Invalid Testcases base path");
			}
			gatfConfig.setTestCasesBasePath(gatfConfig.getTestCasesBasePath().trim());
		}
		if(gatfConfig.getOutFilesBasePath()==null) {
			gatfConfig.setOutFilesBasePath(mojo.getRootDir());
		} else {
			if(gatfConfig.getOutFilesBasePath().trim().equals(".") || !new File(gatfConfig.getOutFilesBasePath()).exists()) {
				throw new RuntimeException("Invalid Out files base path");
			}
			gatfConfig.setOutFilesBasePath(gatfConfig.getOutFilesBasePath().trim());
		}
		if(StringUtils.isBlank(gatfConfig.getTestCaseDir()) || gatfConfig.getTestCaseDir().trim().equals(".")) {
			isChanged = true;
			gatfConfig.setTestCaseDir(null);
		} else {
			if(!new File(gatfConfig.getTestCasesBasePath(), gatfConfig.getTestCaseDir().trim()).exists()) {
				throw new RuntimeException("Invalid Testcasess directory");
			}
			gatfConfig.setTestCaseDir(gatfConfig.getTestCaseDir().trim());
		}
		if(gatfConfig.getOutFilesDir()==null) {
			isChanged = true;
			gatfConfig.setOutFilesDir("out");
		} else {
			if(gatfConfig.getOutFilesDir().trim().equals(".") || !new File(gatfConfig.getOutFilesBasePath(), gatfConfig.getOutFilesDir().trim()).exists()) {
				//throw new RuntimeException("Invalid Out files directory");
				new File(gatfConfig.getOutFilesBasePath(), gatfConfig.getOutFilesDir().trim()).mkdir();
			}
			gatfConfig.setOutFilesDir(gatfConfig.getOutFilesDir().trim());
		}
		if(gatfConfig.isEnabled()==null) {
			isChanged = true;
			gatfConfig.setEnabled(true);
		}
		if(gatfConfig.getConcurrentUserSimulationNum()==null) {
			isChanged = true;
			gatfConfig.setConcurrentUserSimulationNum(0);
		}
		if(gatfConfig.getHttpConnectionTimeout()==null) {
			isChanged = true;
			gatfConfig.setHttpConnectionTimeout(10000);
		}
		if(gatfConfig.getHttpRequestTimeout()==null) {
			isChanged = true;
			gatfConfig.setHttpRequestTimeout(10000);
		}
		if(gatfConfig.getLoadTestingReportSamples()==null) {
			isChanged = true;
			gatfConfig.setLoadTestingReportSamples(3);
		}
		if(gatfConfig.getConcurrentUserRampUpTime()==null) {
			isChanged = true;
			gatfConfig.setConcurrentUserRampUpTime(0L);
		}
		if(gatfConfig.getNumConcurrentExecutions()==null) {
			isChanged = true;
			gatfConfig.setNumConcurrentExecutions(1);
		}
		if(gatfConfig.getRepeatSuiteExecutionNum()==null) {
			isChanged = true;
			gatfConfig.setRepeatSuiteExecutionNum(0);
		}
        if (gatfConfig.getSeleniumScriptRetryCount() == null) {
        	isChanged = true;
        	gatfConfig.setSeleniumScriptRetryCount(0);
        }
		
		// D_* environment overrides apply IN MEMORY only (they are per-machine: persisting them wrote this
		// machine's JAVA_HOME / jar path / driver paths into the shared project config).
		String tmp = System.getProperty("D_JAVA_HOME")!=null?System.getProperty("D_JAVA_HOME"):System.getenv("D_JAVA_HOME");
		if(tmp!=null) {
			gatfConfig.setJavaHome(tmp);
		}
		
		boolean isDocker = false;
		tmp = System.getProperty("D_DOCKER")!=null?System.getProperty("D_DOCKER"):System.getenv("D_DOCKER");
		if("true".equalsIgnoreCase(tmp)) {
			isDocker = true;
			gatfConfig.setTestCasesBasePath("/workdir");
			gatfConfig.setOutFilesBasePath("/workdir");
		}
		
		tmp = System.getProperty("D_CHROME_DRIVER")!=null?System.getProperty("D_CHROME_DRIVER"):System.getenv("D_CHROME_DRIVER");
		if(tmp!=null && gatfConfig.getSeleniumDriverConfigs()!=null) {
			if(gatfConfig.getSeleniumDriverConfigs().length>0) {
				for (SeleniumDriverConfig sc : gatfConfig.getSeleniumDriverConfigs()) {
					if(sc.getName().equalsIgnoreCase("chrome")) {
									sc.setPath(tmp);
						if(isDocker) {
							// Δ233: quote-aware (was: replace("--no-sandbox", "") + collapse whitespace, which cut
							// "--no-sandbox-x" and squeezed spaces inside a quoted value)
							java.util.List<String> args = new java.util.ArrayList<String>();
							args.add("--no-sandbox");
							for (String a : com.gatf.selenium.DriverArgs.split(sc.getArguments())) {
								if(!a.isEmpty() && !a.equals("--no-sandbox")) args.add(a);
							}
							sc.setArguments(com.gatf.selenium.DriverArgs.join(args));
						}
					}
				}
			}
		}
		
		tmp = System.getProperty("D_FF_DRIVER")!=null?System.getProperty("D_FF_DRIVER"):System.getenv("D_FF_DRIVER");
		if(tmp!=null && gatfConfig.getSeleniumDriverConfigs()!=null) {
			if(gatfConfig.getSeleniumDriverConfigs().length>0) {
				for (SeleniumDriverConfig sc : gatfConfig.getSeleniumDriverConfigs()) {
					if(sc.getName().equalsIgnoreCase("firefox")) {
									sc.setPath(tmp);
					}
				}
			}
		}
		
		tmp = System.getProperty("D_GATF_JAR")!=null?System.getProperty("D_GATF_JAR"):System.getenv("D_GATF_JAR");
		if(tmp!=null) {
			gatfConfig.setGatfJarPath(tmp);
		}
		
		if(isChanged && persist)
		{
			synchronized (mojo) {
				// never persist the server's own root dir as an absolute base path (keeps project configs portable;
				// already-pinned configs heal on their next save). A deliberately different path is kept as-is.
				String tcb = gatfConfig.getTestCasesBasePath(), ofb = gatfConfig.getOutFilesBasePath();
				try {
					if(isRootDir(tcb, mojo)) gatfConfig.setTestCasesBasePath(null);
					if(isRootDir(ofb, mojo)) gatfConfig.setOutFilesBasePath(null);
					FileUtils.writeStringToFile(targetFile, targetFile.getName().toLowerCase().endsWith(".xml") ? GatfTestCaseExecutorUtil.getConfigStrXml(gatfConfig) : GatfTestCaseExecutorUtil.getConfigStrJson(gatfConfig), "UTF-8");
				} finally {
					gatfConfig.setTestCasesBasePath(tcb);
					gatfConfig.setOutFilesBasePath(ofb);
				}
			}
		}
	}

	static boolean isRootDir(String path, GatfConfigToolMojoInt mojo) {
		if(path == null || mojo.getRootDir() == null) return false;
		try {
			return new File(path).getCanonicalFile().equals(new File(mojo.getRootDir()).getCanonicalFile());
		} catch (IOException e) {
			return false;
		}
	}

	protected static void createConfigFileIfNotExists(GatfConfigToolMojoInt mojo, boolean isExecutor, Object config)
	{
		if(isExecutor && !new File(mojo.getRootDir(), "gatf-config.xml").exists() && !new File(mojo.getRootDir(), "gatf-config.json").exists()) {
			try {
				synchronized (mojo) {
					new File(mojo.getRootDir(), "gatf-config.json").createNewFile();
				}
				GatfExecutorConfig gatfConfig = config==null?new GatfExecutorConfig():(GatfExecutorConfig)config;
				if(config==null) {
					// M1/M2: new projects get auto-wait and web-first assertions (existing configs are untouched)
					gatfConfig.setAutoWait(true);
					gatfConfig.setWebFirstAssertions(true);
				}
				sanitizeAndSaveGatfConfig(gatfConfig, mojo, false);
			} catch (IOException e) {
			}
        } else if(!isExecutor && !new File(mojo.getRootDir(), "gatf-generator.xml").exists() && !new File(mojo.getRootDir(), "gatf-generator.json").exists()) {
			try {
				synchronized (mojo) {
					new File(mojo.getRootDir(), "gatf-generator.xml").createNewFile();
				}
				GatfConfiguration gatfConfig = config==null?new GatfConfiguration():(GatfConfiguration)config;
				synchronized (mojo) {
					FileUtils.writeStringToFile(new File(mojo.getRootDir(), "gatf-generator.xml"), GatfTestGeneratorUtil.getConfigStr(gatfConfig), "UTF-8");
				}
			} catch (IOException e) {
			}
        }
	}
	
	public static void main(String[] args) throws Exception {
		if(args.length>3 && args[0].equals("-configtool") && !args[1].trim().isEmpty() 
				&& !args[2].trim().isEmpty() && !args[3].trim().isEmpty()) {
			GatfConfigToolUtil mojo = new GatfConfigToolUtil();
			mojo.port = 9080;
			try {
				mojo.port = Integer.parseInt(args[1].trim());
			} catch (Exception e) {
			}
			mojo.ipAddress = args[2].trim();
			String cwd = System.getProperty("user.dir");
			if(!new File(cwd).isAbsolute()) {
				throw new RuntimeException("Invalid root dir, current Working directory should be an absolute path");
			}
			if(args[3].trim().equals(".")) {
				mojo.setRootDir(cwd);
			} else if(new File(args[3].trim()).exists()) {
				mojo.setRootDir(new File(args[3].trim()).getAbsolutePath());
			} else {
				if(new File(cwd + File.separatorChar + args[3].trim()).exists()) {
					mojo.setRootDir(new File(cwd + File.separatorChar + args[3].trim()).getAbsolutePath());
				} else {
					throw new RuntimeException("Invalid root dir");
				}
			}
			if(mojo.getRootDir().charAt(mojo.getRootDir().length()-1)=='/') {
				mojo.setRootDir(mojo.getRootDir().substring(0, mojo.getRootDir().length()-1));
			}
			mojo.execute();
		}
	}
	
	protected static void handleError(Throwable e, GatfResponse response, HttpStatus status) throws IOException
	{
		String configJson = e.getMessage()==null?ExceptionUtils.getStackTrace(e):e.getMessage();
		if(e instanceof GatfRunTimeError) {
			Map<String, Object> h = new HashMap<>();
			ReportHandler.updatePaths("sel", h);
			h.put("error", ((GatfRunTimeError)e).getDetails());
			h.put("errorType", com.gatf.selenium.ErrorType.typeOf(((GatfRunTimeError)e).getDetails()));   // Δ244b
			if(((GatfRunTimeError)e).links!=null) h.putAll(((GatfRunTimeError)e).links);   // Δ243a: report, reportIndex
			configJson = WorkflowContextHandler.OM.writeValueAsString(h);
			response.setContentType(MediaType.APPLICATION_JSON + "; charset=utf-8");
		} else if(e instanceof GatfRunTimeErrors) {
			GatfRunTimeErrors errs = (GatfRunTimeErrors)e;
			Set<String> uniq = new HashSet<>();
			List<Object[]> alldets = new ArrayList<>();
			for (int i=0;i<errs.getAll().size();i++) {
				if(errs.getAll().get(i) instanceof GatfSelCodeParseError && ((GatfSelCodeParseError)errs.getAll().get(i)).getAllErrors().size()>0) {
					for(GatfSelCodeParseError ge : ((GatfSelCodeParseError)errs.getAll().get(i)).getAllErrors()) {
						String key = "";
						if(ge.getDetails()!=null) {
							for (Object o : ge.getDetails()) {
								key += o!=null?o.toString():"";
							}
							if(!uniq.contains(key)) {
								alldets.add(ge.getDetails());
								uniq.add(key);
							}
						}
					}
				} else {
					String key = "";
					if(errs.getAll().get(i).getDetails()!=null) {
						for (Object o : errs.getAll().get(i).getDetails()) {
							key += o!=null?o.toString():"";
						}
						if(!uniq.contains(key)) {
							alldets.add(errs.getAll().get(i).getDetails());
							uniq.add(key);
						}
					}
				}
			}
			Map<String, Object> h = new HashMap<>();
			List<Object[]> others = new ArrayList<>();

			if(alldets.size()>0) {
			h.put("error", alldets.get(0));
			h.put("errorType", com.gatf.selenium.ErrorType.typeOf(alldets.get(0)));   // Δ244b
				for (int i=1;i<alldets.size();i++) {
					others.add(alldets.get(i));
				}
			}
			
			h.put("others", others);
			if(errs.links!=null) h.putAll(errs.links);   // Δ243a: report, reportIndex
			ReportHandler.updatePaths("sel", h);
			configJson = WorkflowContextHandler.OM.writeValueAsString(h);
			response.setContentType(MediaType.APPLICATION_JSON + "; charset=utf-8");
		}
		response.setContentLength(configJson.getBytes("UTF-8").length);
        response.getWriter().write(configJson);
		response.setStatus(status==null?HttpStatus.INTERNAL_SERVER_ERROR_500:status);
		if(status==null && !(e instanceof GatfRunTimeErrors && ((GatfRunTimeErrors)e).onlyBrowserClosed()) && !(e instanceof com.gatf.selenium.SeleniumTest.BrowserClosedException))e.printStackTrace();   // Δ243a: one line for a closed browser
	}
	
	protected static void handleErrorJson(Throwable e, GatfResponse response, HttpStatus status) throws IOException
	{
		String configJson = e.getMessage()==null?ExceptionUtils.getStackTrace(e):e.getMessage();
		response.setContentType(MediaType.APPLICATION_XML + "; charset=utf-8");
		response.setContentLength(configJson.getBytes("UTF-8").length);
        response.getWriter().write(configJson);
		response.setStatus(status==null?HttpStatus.INTERNAL_SERVER_ERROR_500:status);
		if(status==null)e.printStackTrace();
	}
	
	public static GatfExecutorConfig getGatfExecutorConfig(GatfConfigToolMojoInt mojo, GatfExecutorConfig config) throws Exception
	{
		return getGatfExecutorConfig(mojo, config, null);
	}

	// Filename-aware config load/save. When configFileName names a valid selectable config (root-dir
	// gatf-config*.{json,xml} or configs/<file>, path-guarded, .json/.xml), that file is the one loaded (when
	// config==null) AND the one the sanitize save-back writes to (in its own format). When it is blank/invalid,
	// behaviour is exactly the legacy default: load gatf-config.json (else .xml), save-back to gatf-config.json.
	public static GatfExecutorConfig getGatfExecutorConfig(GatfConfigToolMojoInt mojo, GatfExecutorConfig config, String configFileName) throws Exception
	{
		createConfigFileIfNotExists(mojo, true, config);
		File selected = selectedExecutorConfigFile(mojo, configFileName);
		GatfExecutorConfig gatfConfig = config;
		if(gatfConfig == null)
		{
			File loadFile = selected != null ? selected
					: (new File(mojo.getRootDir(), "gatf-config.json").exists()
						? new File(mojo.getRootDir(), "gatf-config.json")
						: new File(mojo.getRootDir(), "gatf-config.xml"));
			synchronized (mojo) {
				try (FileInputStream in = new FileInputStream(loadFile)) {   // Δ240c: closed (was leaked)
					gatfConfig = GatfTestCaseExecutorUtil.getConfig(in, loadFile.getName().toLowerCase().endsWith(".xml"));
				}
			}
		}
		if(gatfConfig == null) {
			throw new RuntimeException("Invalid configuration present");
		}
		if(config == null) {
			sanitizeGatfConfigInMemory(gatfConfig, mojo);   // Δ240c: a load never writes the file
		} else {
			File saveFile = selected != null ? selected : new File(mojo.getRootDir(), "gatf-config.json");
			sanitizeAndSaveGatfConfig(gatfConfig, mojo, true, saveFile);   // explicit Save
		}
		return gatfConfig;
	}

	// Resolve a selectable executor config file (root-dir gatf-config*.{json,xml} or configs/<file>),
	// path-traversal guarded, .json/.xml only. Returns null when blank/unresolvable (caller uses the default).
	public static File selectedExecutorConfigFile(GatfConfigToolMojoInt mojo, String configRelPath) throws IOException
	{
		if(StringUtils.isBlank(configRelPath)) return null;
		File root = new File(mojo.getRootDir()).getCanonicalFile();
		File target = new File(root, configRelPath).getCanonicalFile();
		if(!target.getPath().equals(root.getPath()) && !target.getPath().startsWith(root.getPath() + File.separator)) return null;
		if(!target.isFile()) return null;
		String ln = target.getName().toLowerCase();
		if(!ln.endsWith(".json") && !ln.endsWith(".xml")) return null;
		return target;
	}

	
	protected static GatfConfiguration getGatfConfiguration(GatfConfigToolMojoInt mojo, GatfConfiguration config) throws Exception
	{
		createConfigFileIfNotExists(mojo, false, config);
		GatfConfiguration gatfConfig = config;
		if(gatfConfig == null)
		{
			gatfConfig = GatfTestGeneratorUtil.getConfig(new FileInputStream(new File(mojo.getRootDir(), "gatf-generator.xml")));
		}
		if(gatfConfig == null) {
			throw new RuntimeException("Invalid configuration present");
		}
		if(gatfConfig.getResourcepath()==null)
		{
			gatfConfig.setResourcepath(mojo.getRootDir() + "/generated");
		}
		if(config != null) {   // Δ240c: only an explicit Save writes gatf-generator.xml (a load fills defaults in memory)
			synchronized (mojo) {
				FileUtils.writeStringToFile(new File(mojo.getRootDir(), "gatf-generator.xml"),  GatfTestGeneratorUtil.getConfigStr(gatfConfig), "UTF-8");
			}
		}
		return gatfConfig;
	}
	
	public AcceptanceTestContext getContext() {
		return context;
	}

	public void setContext(AcceptanceTestContext context) {
		this.context = context;
	}

	public TestCase getAuthTestCase() {
		return authTestCase;
	}

	public void setAuthTestCase(TestCase authTestCase) {
		this.authTestCase = authTestCase;
	}
    
	public String getRootDir() {
	    return rootDir;
	}

	public void setRootDir(String rootDir) {
	    this.rootDir = rootDir;
	}
}
