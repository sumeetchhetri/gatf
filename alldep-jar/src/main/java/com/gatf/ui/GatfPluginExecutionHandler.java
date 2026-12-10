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

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import javax.ws.rs.core.MediaType;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import com.gatf.ui.http.Method;
import com.gatf.ui.http.GatfHttpHandler;
import com.gatf.ui.http.GatfRequest;
import com.gatf.ui.http.GatfResponse;
import com.gatf.ui.http.HttpStatus;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.type.TypeFactory;
import com.gatf.GatfPlugin;
import com.gatf.GatfPluginConfig;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.TestFilter;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.report.ReportHandler;
import com.gatf.executor.report.RuntimeReportUtil;
import com.gatf.generator.core.GatfConfiguration;
import com.gatf.selenium.SeleniumTest.GatfRunTimeError;
import com.gatf.selenium.SeleniumTest.GatfRunTimeErrors;

public class GatfPluginExecutionHandler implements GatfHttpHandler {

	private AtomicBoolean isStarted = new AtomicBoolean(false);
	
	private AtomicBoolean isJsonErr = new AtomicBoolean(false);
	
	private AtomicBoolean isDone = new AtomicBoolean(false);
	
	private AtomicReference<byte[]> leftOver = new AtomicReference<byte[]>();
	
	private Thread _executorThread = null;
	
	private volatile String status = "";
	
	private GatfConfigToolMojoInt mojo;
	
	private Function<String, GatfPlugin> f;
	
	public GatfPluginExecutionHandler(GatfConfigToolMojoInt mojo, Function<String, GatfPlugin> f) {
		super();
		this.mojo = mojo;
		this.f = f;
	}

	@Override
	public void service(GatfRequest request, GatfResponse response) throws Exception {
		AcceptanceTestContext.checkAuthAndSetCors(mojo, request, response);
		if(response.getStatus()==401) return;
	    response.setHeader("Cache-Control", "no-cache, no-store");
    	GatfPluginConfig gatfConfig = null;
    	final String pluginType = request.getParameter("pluginType");
    	Map<String, Object> out = new HashMap<>();
		try {
			gatfConfig = getGatfPluginConfig(pluginType, mojo, request.getParameter("config"));
			if(request.getMethod().equals(Method.GET) ) {
				if(isStarted.get()) {
					out.put("is_paused", mojo.getContext()!=null && mojo.getContext().isPauseElSearch(false)); // wave-3 merge: null right after PUT /execute
					if(pluginType.startsWith("executor-")) {
						byte[] status = RuntimeReportUtil.getEntry();
						if(status==null) {
							out.put("error", "Execution already in progress..");
							throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
						} else {
							throw new RuntimeException(new String(status, "UTF-8"));
						}
					}
					out.put("error", "Execution already in progress..");
					throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
				} else if(isDone.get()) {
					isDone.set(false);
					isStarted.set(false);
					
					String temp = status;
					status = "";
					if(isJsonErr.get()) {
						isJsonErr.set(false);
						throw new RuntimeException(temp);
					}
					if(StringUtils.isNotBlank(temp)) {
						out.put("error", "Execution failed with Error - " + temp);
						throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
					}
					
					out.put("error", "Execution completed, check Reports Section");
					ReportHandler.updatePaths(pluginType.startsWith("executor-api")?"api":"sel", out);
					String text = WorkflowContextHandler.OM.writeValueAsString(out);
        			response.setContentType(MediaType.APPLICATION_JSON + "; charset=utf-8");
		            response.setContentLength(text.getBytes("UTF-8").length);
		            response.getWriter().write(text);
        			response.setStatus(HttpStatus.OK_200);
				} else if(!isStarted.get()) {
					out.put("error", "Please Start the Execution..");
					throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
				} else {
					out.put("error", "Unknown Error..");
					throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
				}
			}
			else if(request.getMethod().equals(Method.PUT)) {
				List<String> files = WorkflowContextHandler.OM.readValue(request.getInputStream(), 
						TypeFactory.defaultInstance().constructCollectionType(List.class, String.class));
				// Execute view: the CLI's --grep / --grep-invert / --tag selection for this run (null = everything)
				TestFilter filter;
				try {
					filter = TestFilter.fromQuery(request.getParameter("grep"), request.getParameter("grepInvert"), request.getParameter("tag"));
				} catch (IllegalArgumentException e) {
					out.put("error", "Execution failed with Error - " + e.getMessage());
					throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
				}
				// Δ235: Re-run failed (Execute view / Reports): `lastFailed=failed|warned` narrows the run to the failed tests of the
				// out folder's gatf-results.json, the same selection as `gatf test --last-failed`; no files = the report's files
				com.gatf.rerun.LastFailed rerun = null;
				if(StringUtils.isNotBlank(request.getParameter("lastFailed")) && gatfConfig instanceof GatfExecutorConfig && !isStarted.get() && !isDone.get()) {
					try {
						rerun = com.gatf.rerun.LastFailed.forConsole(com.gatf.rerun.LastFailed.consoleReport((GatfExecutorConfig) gatfConfig, mojo.getRootDir()), request.getParameter("lastFailed"));
					} catch (IllegalArgumentException e) {
						out.put("error", "Execution failed with Error - " + e.getMessage());
						throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
					}
					filter = rerun.narrow(filter);
					if(files == null || files.isEmpty()) files = rerun.files(pluginType.equals("executor-api"));
				}
				final List<String> runFiles = files;
				final TestFilter runFilter = filter;
				final com.gatf.rerun.LastFailed runRerun = rerun;
				
				if(!isStarted.get() && !isDone.get()) {
					// Δ173: the Execute view's environment profile (blank = GATF_ENV, else the config's defaultProfile);
					// an unknown name fails here, before the run starts
					if(gatfConfig instanceof GatfExecutorConfig) {
						try {
							String envName = request.getParameter("env");
							if(StringUtils.isBlank(envName) && runRerun != null) envName = runRerun.env();   // Δ235: the failed run's profile
							com.gatf.executor.env.EnvProfiles.apply((GatfExecutorConfig) gatfConfig, envName);
						} catch (IllegalArgumentException e) {
							out.put("error", "Execution failed with Error - " + e.getMessage());
							throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
						}
					}
					leftOver.set(null);
					isStarted.set(true);
					isJsonErr.set(false);
					if(pluginType.startsWith("executor-")) {
						RuntimeReportUtil.registerConfigUI();
					}
					final GatfPluginConfig config = gatfConfig;
					_executorThread = new Thread(new Runnable() {
						public void run() {
							GatfPlugin executorMojo = f.apply(pluginType);
							// Δ235: a console run writes the CLI's gatf-results.json / gatf-junit.xml too, so Re-run failed has a report
							final boolean ciReports = pluginType.startsWith("executor-") && !com.gatf.log.RunConsole.isActive();
    						try {
    							TestFilter.activateForThread(runFilter);   // E12: this run only (this thread), not a concurrent Play
    							if(runRerun != null) com.gatf.rerun.RerunScope.requestForThread(runRerun.subtestRows());   // Δ235
    							if(ciReports) com.gatf.log.RunConsole.activate();
    							if(pluginType.equals("executor-api")) {
    								executorMojo.doExecute(config, runFiles);
    							} else {
    								executorMojo.doSeleniumTest(config, runFiles);
    							}
								initializeMojoProps(executorMojo, mojo);
							} catch (Throwable e) {
								if(e instanceof GatfRunTimeErrors) {
									// Δ163h: the run's "some scripts failed" signal; each failure was printed (with its line) as it happened
									System.out.println(((GatfRunTimeErrors)e).getAll().size() + " seleasy script failure(s) in this run: see above and the run's report");
								} else {
									e.printStackTrace();
								}
								if(e instanceof GatfRunTimeError) {
									Map<String, Object> h = new HashMap<>();
									h.put("error", ((GatfRunTimeError)e).getDetails());
									h.put("errorType", com.gatf.selenium.ErrorType.typeOf(((GatfRunTimeError)e).getDetails()));   // Δ244b
									try {
										status = WorkflowContextHandler.OM.writeValueAsString(h);
										isJsonErr.set(true);
									} catch (JsonProcessingException e1) {
									}
								} else if(e instanceof GatfRunTimeErrors) {
									GatfRunTimeErrors errs = (GatfRunTimeErrors)e;
									Map<String, Object> h = new HashMap<>();
									h.put("error", errs.getAll().get(0).getDetails());
									h.put("errorType", com.gatf.selenium.ErrorType.typeOf(errs.getAll().get(0).getDetails()));   // Δ244b
									List<Object[]> others = new ArrayList<>();
									for (int i=1;i<errs.getAll().size();i++) {
										others.add(errs.getAll().get(i).getDetails());
									}
									h.put("others", others);
									try {
										status = WorkflowContextHandler.OM.writeValueAsString(h);
										isJsonErr.set(true);
									} catch (JsonProcessingException e1) {
									}
								}
								if(!isJsonErr.get()) {
									if(e.getMessage()!=null)
										status = e.getMessage();
									else
										status = ExceptionUtils.getStackTrace(e);
								}
							} finally { 
								TestFilter.activateForThread(null);
								if(ciReports) {
									try {
										com.gatf.log.RunConsole.finish();   // Δ235: writes the CI reports; never changes the run's outcome
									} catch (RuntimeException e) {
										System.out.println("CI reports not written: " + e.getMessage());
									}
									if(runRerun != null) runRerun.afterRun(com.gatf.log.RunConsole.reportDir(), System.out);
								}
								if(runRerun != null) com.gatf.rerun.RerunScope.requestForThread(null);
								try { executorMojo.shutdown(); } finally { RunGate.exit(RunGate.CONSOLE); }   // Δ197
							}
    						
    						//This while loop makes the UI wait to finish loading all sample summary
    						//while(!RuntimeReportUtil.isDone()) {
    						    try {
                                    Thread.sleep(2000);
                                } catch (InterruptedException e) {
                                } 
    						//}
    						
    						isDone.set(true);
							isStarted.set(false);

							if(pluginType.startsWith("executor-")) {
								byte[] status = RuntimeReportUtil.getEntry();
								if(status!=null && status.length>0) {
									leftOver.set(status);
								}
								RuntimeReportUtil.unRegisterConfigUI();
							}
						}

						private void initializeMojoProps(GatfPlugin executorMojo, GatfConfigToolMojoInt mojo) {
							if(executorMojo instanceof GatfTestCaseExecutorUtil) {
								mojo.setContext(((GatfTestCaseExecutorUtil)executorMojo).getContext());
								mojo.setAuthTestCase(((GatfTestCaseExecutorUtil)executorMojo).getAuthTestCase());
							}
						}
					});
					boolean isLoadTestingEnabled = false;
					if(config instanceof GatfExecutorConfig) {
						GatfExecutorConfig econfig = (GatfExecutorConfig)config;
						isLoadTestingEnabled = econfig.isLoadTestingEnabled() && econfig.getLoadTestingTime() > 10000 && !econfig.isCompareEnabled();
					}
					if(!RunGate.tryEnter(RunGate.CONSOLE)) {   // Δ197: a scheduled run is using the out folder
						isStarted.set(false);
						if(pluginType.startsWith("executor-")) RuntimeReportUtil.unRegisterConfigUI();
						out.put("error", "A scheduled run is in progress, start this run when it ends");
						throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
					}
					_executorThread.start();
					out.put("error", "Execution Started");
					out.put("loadTestingEnabled", isLoadTestingEnabled);
					String text = WorkflowContextHandler.OM.writeValueAsString(out);
        			response.setContentType(MediaType.APPLICATION_JSON + "; charset=utf-8");
		            response.setContentLength(text.getBytes("UTF-8").length);
		            response.getWriter().write(text);
        			response.setStatus(HttpStatus.OK_200);
				} else if(isDone.get()) {
					isDone.set(false);
					isStarted.set(false);
					
					String temp = status;
					status = "";
					if(isJsonErr.get()) {
						isJsonErr.set(false);
						throw new RuntimeException(temp);
					}
					if(StringUtils.isNotBlank(temp)) {
						out.put("error", "Execution failed with Error - " + temp);
						throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
					}
					
					out.put("error", "Execution completed, check Reports Section");
					ReportHandler.updatePaths(pluginType.startsWith("executor-api")?"api":"sel", out);
					byte[] text = WorkflowContextHandler.OM.writeValueAsBytes(out);
					if(leftOver.get()!=null) {
						text = new String(leftOver.get(), "UTF-8").replaceFirst("Execution already in progress..", "Execution completed, check Reports Section").getBytes("UTF-8");
					}
        			response.setContentType(MediaType.APPLICATION_JSON + "; charset=utf-8");
		            response.setContentLength(text.length);
		            response.getOutputStream().write(text);
        			response.setStatus(HttpStatus.OK_200);
				} else if(isStarted.get()) {
					out.put("error", "Execution already in progress..");
					out.put("is_paused", mojo.getContext()!=null && mojo.getContext().isPauseElSearch(false)); // wave-3 merge: null right after PUT /execute
					throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
				} else {
					out.put("error", "Unknown Error...");
					throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
				}
        	} else if(request.getMethod().equals(Method.DELETE) ) {
        		if(pluginType.startsWith("executor-")) {
					RuntimeReportUtil.unRegisterConfigUI();
				}
        		if(isStarted.get() && _executorThread!=null) {
        			_executorThread.interrupt();
        			_executorThread = null;
				} else if(!isStarted.get()) {
					out.put("error", "Testcase execution is not in progress...");
					throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
				} else if(isDone.get()) {
					isDone.set(false);
					isStarted.set(false);
					isJsonErr.set(false);
					
					String temp = status;
					status = "";
					if(isJsonErr.get()) {
						throw new RuntimeException(temp);
					}
					if(StringUtils.isNotBlank(temp)) {
						out.put("error", "Execution failed with Error - " + temp);
						throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
					}
					
					out.put("error", "Execution completed, check Reports Section");
					ReportHandler.updatePaths(pluginType.startsWith("executor-api")?"api":"sel", out);
					String text = WorkflowContextHandler.OM.writeValueAsString(out);
        			response.setContentType(MediaType.APPLICATION_JSON + "; charset=utf-8");
		            response.setContentLength(text.getBytes("UTF-8").length);
		            response.getWriter().write(text);
        			response.setStatus(HttpStatus.OK_200);
				} else {
					out.put("error", "Unknown Error..");
					throw new RuntimeException(WorkflowContextHandler.OM.writeValueAsString(out));
				}
        	}
		} catch (Exception e) {
			GatfConfigToolUtil.handleErrorJson(e, response, HttpStatus.BAD_REQUEST_400);
			return;
		}
    }
	
	protected static GatfPluginConfig getGatfPluginConfig(String type, GatfConfigToolMojoInt mojo, String configFileName) throws Exception
	{
		if(type.startsWith("executor-"))
		{
			GatfExecutorConfig gatfConfig = GatfConfigToolUtil.getGatfExecutorConfig(mojo, null, configFileName);
			return gatfConfig;
		}
		else
		{
			GatfConfiguration gatfConfig = GatfConfigToolUtil.getGatfConfiguration(mojo, null);
			return gatfConfig;
		}
	}
}
