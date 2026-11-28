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
package com.gatf.executor.executor;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CompletableFuture;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import javax.ws.rs.HttpMethod;
import javax.ws.rs.core.HttpHeaders;
import javax.ws.rs.core.MediaType;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.gatf.GatfAssert;
import org.w3c.dom.Document;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfResponse;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.core.CookieRules;
import com.gatf.executor.core.SessionBridge;
import com.gatf.imports.CurlCommand;
import com.gatf.executor.perf.PerfEngine;
import com.gatf.executor.perf.PerfEngineRegistry;
import com.gatf.executor.perf.PerfEngines;
import com.gatf.executor.perf.PerfSummary;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestFailureReason;
import com.gatf.executor.report.TestCaseReport.TestStatus;
import com.gatf.executor.validator.JSONResponseValidator;
import com.gatf.executor.validator.NoContentResponseValidator;
import com.gatf.executor.validator.SOAPResponseValidator;
import com.gatf.executor.validator.TextResponseValidator;
import com.gatf.executor.validator.XMLResponseValidator;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;


/**
 * @author Sumeet Chhetri
 * The main executor class which handles http layer invocations/reponse handling
 * Uses the async-http-client library to make the execution performant/concurrent
 */
public class TestCaseExecutorUtil {

	private Logger logger = LogManager.getLogger(TestCaseExecutorUtil.class.getSimpleName());
	
	private static final JSONResponseValidator jsonResponseValidator = new JSONResponseValidator();
	
	private static final XMLResponseValidator xmlResponseValidator = new XMLResponseValidator();
	
	private static final SOAPResponseValidator soapResponseValidator = new SOAPResponseValidator();
	
	private static final TextResponseValidator textResponseValidator = new TextResponseValidator();
	
	private static final NoContentResponseValidator noContentResponseValidator = new NoContentResponseValidator(); 
	
	private HttpClient client;
	
	private AcceptanceTestContext context = null;
	
	private boolean singleExecutionContext  = false;
	
	
	private static HttpClient buildHttpClient(AcceptanceTestContext context) {
		Integer cto = context.getGatfExecutorConfig().getHttpConnectionTimeout();
		return sharedClient(context.getGatfExecutorConfig().isAcceptAllCerts(), cto!=null ? cto : 0);
	}

	// delta-102: HttpClient is thread-safe and meant to be long-lived. Clients used to be built per UI run and per
	// Curl/Mail plugin step, and closed only on the happy path (or never), leaking their selector threads. One shared
	// client per distinct (trust-all, connect-timeout, redirect-policy) is created lazily and reused for the JVM's life.
	private static final java.util.concurrent.ConcurrentHashMap<String, HttpClient> CLIENTS = new java.util.concurrent.ConcurrentHashMap<String, HttpClient>();

	// Redirect policy. Default ALWAYS = OkHttp parity (it followed http->https AND https->http). The JDK strips
	// Authorization/Cookie on cross-host redirects (verified, delta-102), as OkHttp did. -Dgatf.http.redirect=normal
	// refuses https->http downgrades; =never follows nothing.
	static HttpClient.Redirect redirectPolicy() {
		String v = System.getProperty("gatf.http.redirect", "always").trim().toLowerCase(java.util.Locale.ROOT);
		if(v.equals("normal")) return HttpClient.Redirect.NORMAL;
		if(v.equals("never")) return HttpClient.Redirect.NEVER;
		return HttpClient.Redirect.ALWAYS;
	}

	static HttpClient sharedClient(boolean acceptAllCerts, int connectTimeoutMs) {
		final boolean trustAll = acceptAllCerts || Boolean.getBoolean("gatf.acceptAllCerts");   // same rule as trustAllSslContext
		final HttpClient.Redirect redirect = redirectPolicy();
		String key = trustAll + "|" + Math.max(0, connectTimeoutMs) + "|" + redirect;
		return CLIENTS.computeIfAbsent(key, k -> {
			SSLContext ssl = trustAll ? trustAllSslContext(true) : null;   // built once per cached client
			HttpClient.Builder b = HttpClient.newBuilder().followRedirects(redirect);
			if(connectTimeoutMs>0) {
				b.connectTimeout(Duration.ofMillis(connectTimeoutMs));
			}
			if(ssl!=null) {
				b.sslContext(ssl);
			}
			return b.build();
		});
	}

	// Trust-all SSLContext for acceptAllCerts mode (self-signed / mismatched certs in test envs), scoped to the
	// client it is installed on. It is an X509ExtendedTrustManager, so JSSE does not wrap it with its endpoint
	// (hostname) identification check. This replaces the JVM-global jdk.internal.httpclient.disableHostnameVerification
	// property, which (a) leaked: one trust-all client (e.g. a Curl/Mail plugin call) disabled hostname checks for
	// EVERY HttpClient in the JVM, and (b) was read once at first HttpClient use, so it silently had no effect when
	// any client (e.g. Selenium's JDK http client) ran first. Both verified on JDK 21 (delta-101).
	private static SSLContext trustAllSslContext(boolean acceptAll) {
		if(!acceptAll && !Boolean.getBoolean("gatf.acceptAllCerts")) {
			return null; // default: standard TLS certificate + hostname verification
		}
		final TrustManager[] trustAllCerts = new TrustManager[] {
				new javax.net.ssl.X509ExtendedTrustManager() {
					public void checkClientTrusted(X509Certificate[] xcs, String string) throws CertificateException {}
					public void checkServerTrusted(X509Certificate[] xcs, String string) throws CertificateException {}
					public void checkClientTrusted(X509Certificate[] xcs, String s, java.net.Socket k) throws CertificateException {}
					public void checkServerTrusted(X509Certificate[] xcs, String s, java.net.Socket k) throws CertificateException {}
					public void checkClientTrusted(X509Certificate[] xcs, String s, javax.net.ssl.SSLEngine e) throws CertificateException {}
					public void checkServerTrusted(X509Certificate[] xcs, String s, javax.net.ssl.SSLEngine e) throws CertificateException {}
					public X509Certificate[] getAcceptedIssuers() {
						return new java.security.cert.X509Certificate[]{};
					}
				}
		};
		try {
			SSLContext ctx = SSLContext.getInstance("TLS");
			ctx.init(null, trustAllCerts, new java.security.SecureRandom());
			return ctx;
		} catch (Exception e) {
			return null;
		}
	}

	private static final java.util.Set<String> RESTRICTED_HEADERS = new java.util.HashSet<String>(
			java.util.Arrays.asList("connection", "content-length", "expect", "host", "upgrade"));

	// HttpRequest.Builder rejects a small set of restricted headers (Host/Content-Length/etc.) the JDK sets
	// itself. Skip them (and anything else the builder rejects) instead of failing.
	private static void addHeaderSafe(HttpRequest.Builder b, String name, String value) {
		if(name==null || value==null || RESTRICTED_HEADERS.contains(name.trim().toLowerCase())) {
			return;
		}
		try {
			b.header(name, value);
		} catch (IllegalArgumentException e) {
		}
	}

	public TestCaseExecutorUtil(AcceptanceTestContext context)
	{
		client = buildHttpClient(context);
		this.context = context;
	}
	
	private TestCaseExecutorUtil(){}
	
	public static TestCaseExecutorUtil getSingleConnection(AcceptanceTestContext context)
	{
		TestCaseExecutorUtil util = new TestCaseExecutorUtil();
		util.client = buildHttpClient(context);
		util.context = context;
		return util;
	}
	
	public static HttpClient getClient() {
		return sharedClient(true, 0);   // shared trust-all client for Curl/Mail plugins (was a new client per call)
	}
	
	public AcceptanceTestContext getContext() {
		return context;
	}

	/**
	 * @param testCase
	 * @param builder
	 * @throws Exception
	 * Handle the request content, handle flows for rest and soap separately...
	 */
	private byte[] handleRequestContent(TestCase testCase, HttpRequest.Builder builder, List<String[]> curlForm) throws Exception
	{
		byte[] raw = null;
		if(com.gatf.protocol.graphql.GraphQLCase.active(testCase)) com.gatf.protocol.graphql.GraphQLCase.prepare(testCase);   // Δ164: POST + JSON headers
		//Set the request body first
		if(testCase.getAcontent()!=null && !testCase.getAcontent().trim().isEmpty() 
				&& !testCase.getMethod().equals(HttpMethod.GET))
		{
			if(!testCase.isSoapBase())
			{
				raw = testCase.getAcontent().getBytes(StandardCharsets.UTF_8);
			}
		}
		else if(testCase.getMultipartContent()!=null && !testCase.getMultipartContent().isEmpty())
		{
			String boundary = "----gatfFormBoundary" + Long.toHexString(System.nanoTime());
			ByteArrayOutputStream mp = new ByteArrayOutputStream();
			boolean anyFormPart = false;
			for (String filedet : testCase.getMultipartContent()) {
				String[] mulff = filedet.split(":");
				if(mulff.length==4 || mulff.length==3) {
					String controlname = mulff[0].trim();
					String type = mulff[1].trim();
					String fileNmOrTxt = mulff[2].trim();
					
					String contType = "";
					if(mulff.length==4)
					{
						contType= mulff[3].trim();
					}
					
					if(!type.equalsIgnoreCase("text") && !type.equalsIgnoreCase("file")) {
						logger.error("Invalid type specified for file upload...skipping value - " + filedet);
						continue;
					}
					if(fileNmOrTxt.isEmpty()) {
						logger.error("No file/text specified for file upload...skipping value - " + filedet);
						continue;
					}
					if(contType.isEmpty() && type.equalsIgnoreCase("text")) {
						logger.error("No mime-type specified...skipping value - " + filedet);
						continue;
					}
					
					if(type.equalsIgnoreCase("file")) {
						try {
							File file = getResourceFile(context.getGatfExecutorConfig().getTestCasesBasePath(), fileNmOrTxt);
							if(!testCase.isSoapBase())
							{
								FileInputStream ffis = new FileInputStream(file);
								byte[] partData = IOUtils.toByteArray(ffis);
								ffis.close();
								mp.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
								mp.write(("Content-Disposition: form-data; name=\"" + controlname + "\"; filename=\"" + fileNmOrTxt + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
								mp.write(partData);
								mp.write("\r\n".getBytes(StandardCharsets.UTF_8));
								anyFormPart = true;
								curlForm.add(new String[] {"file", controlname, file.getAbsolutePath()});
							}
							else
							{
							    FileInputStream fis = new FileInputStream(file);
								byte[] fileData = IOUtils.toByteArray(fis);
								fis.close();
								String fileContents = Base64.getEncoder().encodeToString(fileData);
								if(testCase.getSoapParameterValues()==null)
								{
									testCase.setSoapParameterValues(new HashMap<String, String>());
								}
								testCase.getSoapParameterValues().put(controlname, fileContents);
							}
							
						} catch (Exception e) {
							logger.error("No file found for file upload...skipping value - " + filedet);
							continue;
						}
					} else {
						if(!testCase.isSoapBase())
						{
							mp.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
							mp.write(("Content-Disposition: form-data; name=\"" + controlname + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
							mp.write(fileNmOrTxt.getBytes(StandardCharsets.UTF_8));
							mp.write("\r\n".getBytes(StandardCharsets.UTF_8));
							anyFormPart = true;
							curlForm.add(new String[] {"text", controlname, fileNmOrTxt});
						}
						else
						{
							if(testCase.getSoapParameterValues()==null)
							{
								testCase.setSoapParameterValues(new HashMap<String, String>());
							}
							testCase.getSoapParameterValues().put(controlname, fileNmOrTxt);
						}
					}
				}			
			}
			if(anyFormPart) {
				mp.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
				raw = mp.toByteArray();
				addHeaderSafe(builder, "Content-Type", "multipart/form-data; boundary=" + boundary);
			}
		}
		else if(StringUtils.isNotBlank(testCase.getContentFile()))
		{
			String content = null;
			File file = getResourceFile(context.getGatfExecutorConfig().getTestCasesBasePath(), testCase.getContentFile());
			if(testCase.isSoapBase())
			{
			    FileInputStream fis = new FileInputStream(file);
                byte[] fileData = IOUtils.toByteArray(fis);
                fis.close();
				content = Base64.getEncoder().encodeToString(fileData);
			}
			else
			{
				content = FileUtils.readFileToString(file, "UTF-8");
				// (was String.format("--data-raw \"%s=@%s\" ", path) — one argument for two %s threw
				// MissingFormatArgumentException, failing every non-SOAP case with a contentFile; the body now goes
				// into the cURL line like any inline content)
			}
			raw = content.getBytes(StandardCharsets.UTF_8);
		}
		
		//Now set the URL with authentication tokens etc...
		if(!testCase.isSoapBase()) {
			String turl = testCase.getAurl();
			
			String url = testCase.getAurl();
			if(url.indexOf("?")!=-1) {
				url = url.substring(0, url.indexOf("?"));
			}
			
			if(testCase.getSimulationNumber()>=0 && context.getProviderTestDataMap(context.getGatfExecutorConfig().getAuthDataProvider())!=null
					&& context.getGatfExecutorConfig().isAuthEnabled()
					&& context.getGatfExecutorConfig().getAuthUrl().equals(testCase.getUrl())) 
			{
				String[] authParams = context.getGatfExecutorConfig().getAuthParamDetails();
				List<Map<String, String>> testDataLst = context.getProviderTestDataMap(context.getGatfExecutorConfig().getAuthDataProvider());
				// Δ240e: a disabled (or empty) provider fails the auth case with a reason, not an IndexOutOfBoundsException
				String authRowsProblem = AuthRows.problem(context.getGatfExecutorConfig().getAuthDataProvider(),
						context.disabledProviderMessage(context.getGatfExecutorConfig().getAuthDataProvider()), testDataLst);
				if(authRowsProblem!=null) throw new AssertionError(authRowsProblem);
				String userVal = null, passwordVal = null;
				if(testDataLst.size()>=testCase.getSimulationNumber()) {
					int index = testCase.getSimulationNumber();
					if(index>0)
						index -= 1;
					userVal = testDataLst.get(index).get(authParams[0]);
					passwordVal = testDataLst.get(index).get(authParams[2]);
				} else {
					Random rd = new Random();
					int pos = rd.nextInt(testDataLst.size());
					userVal = testDataLst.get(pos).get(authParams[0]);
					passwordVal = testDataLst.get(pos).get(authParams[2]);
				}
				
				String content = "";
				
				if(authParams[1].equals("header")) {
					if(testCase.getHeaders()==null)
					{
						testCase.setHeaders(new HashMap<String, String>());
					}
					testCase.getHeaders().put(authParams[0], userVal);
				} else if(authParams[1].equals("queryparam")) {
					if(turl.indexOf("?")!=-1 && turl.indexOf("{"+authParams[0]+"}")!=-1) {
						turl = turl.replaceAll("\\{"+authParams[0]+"\\}", userVal);
					}
					else
					{
						if(turl.indexOf("?")!=-1) {
							turl += "&" + authParams[0] + "=" + userVal;
						} else {
							turl += "?" + authParams[0] + "=" + userVal;
						}
					}
				} else if(authParams[1].equals("postparam")) {
					content = authParams[0] + "=" + userVal + "&";
				} else if(authParams[1].equals("content")) {
					String tcon = testCase.getAcontent();
					tcon = tcon.replaceAll("\\{"+authParams[0]+"\\}", userVal);
					content = tcon;
					testCase.setAcontent(content);
				}
				
				if(authParams[3].equals("header")) {
					testCase.getHeaders().put(authParams[2], passwordVal);
				} else if(authParams[3].equals("queryparam")) {
					if(turl.indexOf("?")!=-1 && turl.indexOf("{"+authParams[2]+"}")!=-1) {
						turl = turl.replaceAll("\\{"+authParams[2]+"\\}", passwordVal);
					}
					else
					{
						if(turl.indexOf("?")!=-1) {
							turl += "&" + authParams[2] + "=" + passwordVal;
						} else {
							turl += "?" + authParams[2] + "=" + passwordVal;
						}
					}
				} else if(authParams[3].equals("postparam")) {
					content += authParams[2] + "=" + passwordVal + "&";
				} else if(authParams[1].equals("content")) {
					String tcon = testCase.getAcontent();
					tcon = tcon.replaceAll("\\{"+authParams[2]+"\\}", passwordVal);
					content = tcon;
					testCase.setAcontent(content);
				} 
				
				testCase.setAcontent(content);
				if(StringUtils.isNotBlank(content)) {
					raw = content.getBytes(StandardCharsets.UTF_8);
				}
			}
			
			String authUrl = testCase.isServerApiTarget()?"":context.getGatfExecutorConfig().getAuthUrl();
			String[] authExtractAuthParams = testCase.isServerApiTarget()?context.getGatfExecutorConfig().getServerApiAuthExtractAuthParams()
					:context.getGatfExecutorConfig().getAuthExtractAuthParams();
			
			if(testCase.isSecure() && !authUrl.equals(url)) {
				String sessIdentifier = context.getSessionIdentifier(testCase);
				String tokenNm = authExtractAuthParams[2];
				if(context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase)!=null &&
						context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase).get(tokenNm)!=null)
				{
					sessIdentifier = context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase).get(tokenNm);
				}
				
				GatfAssert.assertNotNull("Authentication Token is null", sessIdentifier);
				
				if(authExtractAuthParams[3].equalsIgnoreCase("queryparam"))
				{
					if(turl.indexOf("?")!=-1 && turl.indexOf("{"+authExtractAuthParams[2]+"}")!=-1) {
						turl = turl.replaceAll("\\{"+authExtractAuthParams[2]+"\\}", sessIdentifier);
					}
					else
					{
						if(turl.indexOf("?")!=-1) {
							String urlpart = turl.substring(0, turl.indexOf("?")+1);
							String paramstr = turl.substring(turl.indexOf("?")+1);
							String[] params = paramstr.split("&");
							boolean isAppendAuthToken = false;
							for (String param : params) {
								String[] pair = param.split("=");
								String key = pair[0];
								String value = pair.length>1?pair[1]:"";
								if(key.trim().equals(authExtractAuthParams[2])) {
									urlpart += (key + "=" + sessIdentifier);
									isAppendAuthToken = true;
								} else {
									urlpart += (key + "=" + value);
								}
								urlpart += "&";
							}
							if(!isAppendAuthToken) {
								urlpart += (authExtractAuthParams[2] + "=" + sessIdentifier);
							}
							turl = urlpart;
						} else {
							turl += "?" + authExtractAuthParams[2] + "=" + sessIdentifier;
						}
					}
				}
				else if(authExtractAuthParams[3].equalsIgnoreCase("header"))
				{
					testCase.getHeaders().put(authExtractAuthParams[2], sessIdentifier);
				}
				else if(authExtractAuthParams[3].equalsIgnoreCase("cookie"))
				{
					// Q8: merge the session cookie into any Cookie header instead of replacing it
					testCase.getHeaders().put("Cookie", CookieRules.merge(testCase.getHeaders().get("Cookie"),
							java.util.Collections.singletonMap(authExtractAuthParams[2], sessIdentifier)));
				}
			}

			String completeUrl = getUrl(testCase.getBaseUrl(), turl);
			
			testCase.setAurl(completeUrl);
			try {
			    builder.uri(URI.create(testCase.getAurl()));
            } catch (IllegalArgumentException e) {
                GatfAssert.assertTrue("Invalid URL, please check the url provided ("+ completeUrl + ")", false);
            }
			
		} else {
			
			GatfAssert.assertNotNull("No wsdlKey specified for SOAP test", testCase.getWsdlKey());
			GatfAssert.assertNotNull("No operation specified for SOAP test", testCase.getOperationName());
			
			String request = testCase.getAcontent();
			
			String soapAction = context.getSoapActions().get(testCase.getWsdlKey()+testCase.getOperationName());
			if (request.contains(AcceptanceTestContext.SOAP_1_1_NAMESPACE)) {
                soapAction = soapAction != null ? "\"" + soapAction + "\"" : "";
                builder.header(AcceptanceTestContext.PROP_SOAP_ACTION_11, soapAction);
                builder.header(AcceptanceTestContext.PROP_CONTENT_TYPE, AcceptanceTestContext.MIMETYPE_TEXT_XML);
                testCase.getHeaders().put(AcceptanceTestContext.PROP_CONTENT_TYPE, AcceptanceTestContext.MIMETYPE_TEXT_XML);
            } else if (request.contains(AcceptanceTestContext.SOAP_1_2_NAMESPACE)) {
                String contentType = AcceptanceTestContext.MIMETYPE_APPLICATION_XML;
                if (soapAction != null) {
                    contentType = contentType + AcceptanceTestContext.PROP_DELIMITER + AcceptanceTestContext.PROP_SOAP_ACTION_12 + "\"" + soapAction + "\"";
                }
                builder.header(AcceptanceTestContext.PROP_CONTENT_TYPE, contentType);
                testCase.getHeaders().put(AcceptanceTestContext.PROP_CONTENT_TYPE, contentType);
            }
			
			String endpoint = context.getSoapEndpoints().get(testCase.getWsdlKey());
			GatfAssert.assertNotNull("No endpoints found for " + testCase.getWsdlKey()
					 + ", please define the wsdlLocFile in your config", endpoint);
			if(testCase.isSecure() && context.getGatfExecutorConfig().isSoapAuthEnabled() 
					&& !context.getGatfExecutorConfig().isSoapAuthTestCase(testCase)) {
				String sessIdentifier = context.getSessionIdentifier(testCase);
				String tokenNm = context.getGatfExecutorConfig().getAuthExtractAuthParams()[2];
				if(context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase)!=null &&
						context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase).get(tokenNm)!=null)
				{
					sessIdentifier = context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase).get(tokenNm);
				}
				
				GatfAssert.assertNotNull("Authentication Token is null", sessIdentifier);
				if(endpoint.indexOf("?")!=-1) {
					endpoint += "&" + context.getGatfExecutorConfig().getSoapAuthExtractAuthParams()[1] + "=" + sessIdentifier;
				} else {
					endpoint += "?" + context.getGatfExecutorConfig().getSoapAuthExtractAuthParams()[1] + "=" + sessIdentifier;
				}
			}
			testCase.setAurl(endpoint);
			
			if(request==null || request.trim().isEmpty())
			{
				Document soapMessage = context.getSoapMessages().get(testCase.getWsdlKey()+testCase.getOperationName());
				SOAPResponseValidator.processSOAPRequest(soapMessage, testCase);
				
				Transformer transformer = TransformerFactory.newInstance().newTransformer();
				transformer.setOutputProperty(OutputKeys.INDENT, "yes");        
				StringWriter sw = new StringWriter();
				StreamResult result = new StreamResult(sw);
				DOMSource source = new DOMSource(soapMessage);
				transformer.transform(source, result);
				request = sw.toString();
				raw = request.getBytes(StandardCharsets.UTF_8);
			}
			
			try {
			    builder.uri(URI.create(testCase.getAurl()));
            } catch (IllegalArgumentException e) {
                GatfAssert.assertTrue("Invalid URL, please check the url provided ("+ testCase.getAurl() + ")", false);
            }
		}
		
		if(testCase.getMethod().equalsIgnoreCase("post") || testCase.getMethod().equalsIgnoreCase("put")) {
			if(raw==null) {
				raw = new byte[0];
			}
		}
		builder.method(testCase.getMethod().toUpperCase(), raw!=null ? BodyPublishers.ofByteArray(raw) : BodyPublishers.noBody());
		return raw;
	}
	
	/**
	 * The report/log cURL line. Q2: written by {@link CurlCommand#format} — values are single-quoted (or $'…' when
	 * needed), so quotes, backslashes and $ in headers/bodies survive a paste into bash, and the line imports back
	 * (Import → cURL) to the same request. Multipart parts are emitted as -F / --form-string instead of the raw
	 * multipart bytes.
	 */
	private String curlize(HttpRequest request, byte[] rawBody, List<String[]> formParts, boolean isLog) {
		boolean compressed = false;
		List<String[]> headers = new ArrayList<String[]>();
		for (Map.Entry<String, List<String>> he : request.headers().map().entrySet()) {
			for (String value : he.getValue()) {
				if ("Accept-Encoding".equalsIgnoreCase(he.getKey()) && "gzip".equalsIgnoreCase(value)) {
					compressed = true;
					continue;      // --compressed sends it
				}
				headers.add(new String[] {he.getKey(), value});
			}
		}
		String body = rawBody != null && rawBody.length > 0 ? new String(rawBody, StandardCharsets.UTF_8) : null;
		String curlCmd = CurlCommand.format(request.method(), request.uri().toString(), headers, body, formParts, compressed);

		if(isLog) {
			logger.info("╭--- cURL (" + request.uri() + ")");
			logger.info(curlCmd);
			logger.info("╰--- (copy and paste the above line to a terminal)");
		}
		return curlCmd;
	}
	
	public CompletableFuture<TestCaseReport> executeTestCase(TestCase testCase, TestCaseReport testCaseReport)
	{
		long start = System.currentTimeMillis();
		
		HttpRequest.Builder builder = HttpRequest.newBuilder();
		
		try {
			if(!testCase.isExternalApi() && !testCase.isDisablePreHooks())
			{
				List<Method> preHook = context.getPrePostHook(testCase, true);
				if(preHook!=null) {
					for (Method method : preHook) {
						method.invoke(null, new Object[]{testCase});
					}
				}
				
				if(testCase.getPreExecutionDataSourceHookName()!=null) {
					// Δ184: a failing pre-execution data-source hook fails the case (the outer catch reports it); it was printStackTrace'd
					context.executeDataSourceHook(testCase.getPreExecutionDataSourceHookName());
				}
			}
			
			if(com.gatf.db.check.DbAssertions.isDbCase(testCase)) return com.gatf.db.check.DbAssertions.runDbCase(context, testCase, testCaseReport, start);   // Δ185: no HTTP call
			if(testCase.getGrpc()!=null) return com.gatf.protocol.grpc.GrpcCaseExecutor.execute(context, testCase, testCaseReport, start);   // Δ165
			
			List<String[]> curlForm = new ArrayList<String[]>();
			byte[] rawBody = handleRequestContent(testCase, builder, curlForm);
			
			boolean hasReferer = false, hasAcceptEncoding = false;
			// Q8: called from a UI script (api plugin) — start from the browser's cookies for this URL; the case's own
			// Cookie header (explicit or from GATF's cookie store) overrides same-named ones
			String browserCookies = browserCookieHeader(testCase);
			if(testCase.getHeaders()!=null)
			{
				for (Map.Entry<String, String> entry : testCase.getHeaders().entrySet()) {
					String value = entry.getValue();
					if(browserCookies!=null && entry.getKey().equalsIgnoreCase("Cookie")) {
						value = CookieRules.merge(browserCookies, value);
						browserCookies = null;
					}
					addHeaderSafe(builder, entry.getKey(), value);
					hasReferer |= entry.getKey().equalsIgnoreCase("Referer");
					hasAcceptEncoding |= entry.getKey().equalsIgnoreCase("Accept-Encoding");
				}
			}
			if(browserCookies!=null) {
				addHeaderSafe(builder, "Cookie", browserCookies);
			}
			// M5: a bearer token the UI keeps in web storage (browserApiStorageToken), unless the case sets Authorization
			String browserAuth = browserAuthorization(testCase);
			if(browserAuth!=null) {
				addHeaderSafe(builder, "Authorization", browserAuth);
			}
			// httpCompressionEnabled: ask for gzip (OkHttp did this implicitly); JdkGatfResponse decodes it
			if(!hasAcceptEncoding && context.getGatfExecutorConfig().isHttpCompressionEnabled()) {
				addHeaderSafe(builder, "Accept-Encoding", "gzip");
			}
			
			if(!hasReferer) {
				addHeaderSafe(builder, "Referer", WorkflowContextHandler.getBaseUrl(testCase.getAurl()));
			}
			
			testCaseReport.setTestCase(testCase);
			builder.timeout(HttpDispatch.timeout(context.getGatfExecutorConfig().getHttpRequestTimeout()));   // Δ204: unset = the hang ceiling, not forever
			HttpRequest request = builder.build();
			
			if(!testCase.isExternalApi() && !testCase.isDisablePreHooks() && testCase.getPreWaitMs()!=null && testCase.getPreWaitMs()>0) {
				Thread.sleep(testCase.getPreWaitMs());
			}
			
			if(testCase.getStream()!=null) return com.gatf.protocol.ws.StreamCaseRunner.run(client, request, testCase, testCaseReport, start, s -> context.getWorkflowContextHandler().evaluateTemplate(testCase, s, context));   // Δ166 WebSocket / SSE
			String curlCmd = curlize(request, rawBody, curlForm, (testCase.isDetailedLog() || context.getGatfExecutorConfig().isDebugEnabled()));
			testCaseReport.setCurlCmd(curlCmd);
			
			if(testCase.getPerfConfig()!=null && testCase.getPerfConfig().getType()!=null && !testCase.getPerfConfig().getType().trim().isEmpty()
					&& !testCase.getPerfConfig().getType().trim().equals("none")) {
				CompletableFuture<TestCaseReport> future = new CompletableFuture<TestCaseReport>();
				// M13: engine registry (built-ins + plugins/ jars); Q1: an unknown type fails the case
				PerfEngine engine = PerfEngines.forType(context, testCase.getPerfConfig().getType());
				if (com.gatf.executor.perf.slo.SloGate.abortRequested()) {   // Δ169: abort-early (opt-in): start no more load
					testCaseReport.setStatus(TestStatus.Skipped.status);
					testCaseReport.setError(com.gatf.executor.perf.slo.SloGate.abortReason());
					testCaseReport.setExecutionTime(System.currentTimeMillis() - start);
					future.complete(testCaseReport);
					return future;
				}
				com.gatf.executor.perf.metrics.LoadMetrics.Session loadMetrics = com.gatf.executor.perf.metrics.LoadMetricsHook.begin(context, testCase);   // Δ170: no-op unless <loadMetrics> is on
				try {
				engine.execute(context, testCase, testCaseReport, isSingleExecutionContext());
				PerfSummary.normalizeAll(engine.name(), testCaseReport.getPerfResult());   // common keys on every tool's result
				com.gatf.executor.perf.slo.SloGate.record(testCase.getName(), testCase.getMethod(), testCase.getUrl(), testCaseReport.getPerfResult());   // Δ169
				} finally {
					com.gatf.executor.perf.metrics.LoadMetricsHook.end(loadMetrics, testCaseReport);   // Δ170: never throws
				}
				future.complete(testCaseReport);
				return future;
			} else {
				TestCaseResponseHandler rp = new TestCaseResponseHandler(testCase, testCaseReport, context, start);
				(com.gatf.protocol.graphql.GraphQLCase.active(testCase) ? com.gatf.protocol.graphql.GraphQLCase.sendAsync(client, request, testCase, context)   // Δ164: schema check + persisted-query retry
						: HttpDispatch.send(client, request)).whenComplete((resp, err) -> rp.handle(resp, err));   // Δ204: no platform thread per request
				return rp.future;
			}
		} catch (Throwable e) {
			testCaseReport.setExecutionTime(System.currentTimeMillis() - start);
			testCaseReport.setStatus(TestStatus.Failed.status);
			testCaseReport.setFailureReason(TestFailureReason.Exception.status);
			testCaseReport.setErrorText(ExceptionUtils.getStackTrace(e));
			testCaseReport.setError(e.getMessage());
			if(e.getMessage()==null && testCaseReport.getErrorText()!=null && testCaseReport.getErrorText().indexOf("\n")!=-1) {
				testCaseReport.setError(testCaseReport.getErrorText().substring(0, testCaseReport.getErrorText().indexOf("\n")));
			}
			e.printStackTrace();
			TestCaseResponseHandler rp = new TestCaseResponseHandler(testCase, testCaseReport, context, start);
			rp.onError(e);
			return rp.future;
		}
	}
	
	/**
	 * Q1: validates perfConfig.type. It used to fall through to autocannon for ANY unrecognised value, so a typo such as
	 * "vegata" silently ran a different tool. Now an unknown type throws, and the enclosing catch fails the test case
	 * with this message. M13: the valid names come from the perf-engine registry (built-ins + plugins/ jars).
	 */
	static String perfToolType(String type) {
		return PerfEngineRegistry.resolve(type, PerfEngines.current()).name();
	}

	private File getResourceFile(String baseFolder, String filename) {
		try {
			File basePath = new File(baseFolder);
			File resource = new File(basePath, filename);
			return resource;
		} catch (Exception e) {
			return null;
		}
	}
	
	/**
	 * @author Sumeet Chhetri
	 * The Async HTTP Response Handler logic returns a TestCaseReport
	 */
	public static class TestCaseResponseHandler {
		private final CompletableFuture<TestCaseReport> future = new CompletableFuture<>();
		
		private TestCase testCase;
		
		private TestCaseReport testCaseReport;
		
		private final AcceptanceTestContext context;
		
		private long start;
		
		public TestCaseResponseHandler(TestCase testCase, TestCaseReport testCaseReport, 
				AcceptanceTestContext context, long start)
		{
			this.testCase = testCase;
			this.testCaseReport = testCaseReport;
			GatfAssert.assertNotNull("Testcase cannot be null", testCase);
			GatfAssert.assertNotNull("TestCaseReport cannot be null", testCaseReport);
			this.context = context;
			GatfAssert.assertNotNull("Context cannot be null", context);
			this.start = start;
			this.testCaseReport.setResponseContentType(testCase.getExpectedResContentType());
			if(com.gatf.protocol.graphql.GraphQLCase.active(testCase)) com.gatf.protocol.graphql.GraphQLCase.maskRequest(testCase, testCaseReport);   // Δ164: error/abort paths too
		}
		
		public void onError(Throwable e) {
			testCaseReport.setStatus(TestStatus.Failed.status);
			testCaseReport.setFailureReason(TestFailureReason.Exception.status);
			testCaseReport.setError(e.getMessage());
			testCaseReport.setErrorText(ExceptionUtils.getStackTrace(e));
			testCase.setFailed(true);
			e.printStackTrace();
			future.completeExceptionally(e);
		}
		
		public void handle(HttpResponse<byte[]> response, Throwable err) {
			if(err!=null) {
				onError(err instanceof java.util.concurrent.CompletionException && err.getCause()!=null ? err.getCause() : err);
				return;
			}
			try {
				GatfResponse gresp = new JdkGatfResponse(response);
				testCaseReport.setExecutionTime(System.currentTimeMillis() - start);
				testCaseReport.setResponseStatusCode(gresp.code());
				// Q2: expectedResCode was stored, exported and shown but never compared with the response
				String statusError = statusMismatch(testCase.getExpectedResCode(), gresp.code());
				if(statusError!=null && testCase.isAbortOnInvalidStatusCode())
				{
					failStatus(statusError);
					gresp.closeBody();
					future.complete(testCaseReport);
					return;
				}
				
				if(testCase.getExpectedResContentType()!=null)
				{
					if(testCase.getExpectedResContentType()!=null && !testCase.getExpectedResContentType().trim().isEmpty()
							&& gresp.headers(HttpHeaders.CONTENT_TYPE)!=null && gresp.headers(HttpHeaders.CONTENT_TYPE).size()>0
							&& gresp.headers(HttpHeaders.CONTENT_TYPE).get(0).indexOf(testCase.getExpectedResContentType())!=0)
					{
						testCaseReport.setError("Expected content type ["+testCase.getExpectedResContentType()
								+"] does not match actual content type ["+gresp.headers(HttpHeaders.CONTENT_TYPE).get(0)+"]");
						testCaseReport.setStatus(TestStatus.Failed.status);
						testCaseReport.setFailureReason(TestFailureReason.InvalidContentType.status);
						if(testCase.isAbortOnInvalidContentType())
						{
							gresp.closeBody();
							future.complete(testCaseReport);
							return;
						}
					}
				}
				else if(gresp.headers(HttpHeaders.CONTENT_TYPE)!=null && gresp.headers(HttpHeaders.CONTENT_TYPE).size()>0)
				{
					testCase.setExpectedResContentType(gresp.headers(HttpHeaders.CONTENT_TYPE).get(0));
				}
				
				String contType = testCase.getExpectedResContentType();
				testCaseReport.setResponseContentType(contType);
				if(contType==null || contType.trim().isEmpty()) {
					contType = "";   // no Content-Type (e.g. 204): MediaType.valueOf(null) / contType.indexOf threw here
				}
				
				testCaseReport.setExecutionTime(System.currentTimeMillis() - start);
				if(contType.isEmpty())
				{
					// no body type to report or validate
				}
				else if(isMatchesContentType(MediaType.APPLICATION_JSON_TYPE, contType) || isMatchesContentType(MediaType.APPLICATION_XML_TYPE, contType)
						|| isMatchesContentType(MediaType.TEXT_PLAIN_TYPE, contType) || isMatchesContentType(MediaType.TEXT_HTML_TYPE, contType)
						|| isMatchesContentType(MediaType.TEXT_XML_TYPE, contType))
				{
					testCaseReport.setResponseContent(gresp.bodyString());
				}
				else if(contType.indexOf("json")!=-1 || contType.indexOf("xml")!=-1 || contType.indexOf("text")!=-1)
				{
					testCaseReport.setResponseContent(gresp.bodyString());
				}
				
				testCaseReport.setResHeaders(gresp.headersMultimap());
				if(!testCase.isSoapBase() && contType.isEmpty()) {
					noContentResponseValidator.validate(gresp, testCase, testCaseReport, context);
					if(!noContentResponseValidator.nodeCheckFailed(testCaseReport))   // Δ187b
					testCaseReport.setStatus(TestStatus.Success.status);
				} else if(!testCase.isSoapBase()) {
					if(isMatchesContentType(MediaType.APPLICATION_JSON_TYPE, testCase.getExpectedResContentType()))
					{
						jsonResponseValidator.validate(gresp, testCase, testCaseReport, context);
					}
					else if(isMatchesContentType(MediaType.APPLICATION_XML_TYPE, testCase.getExpectedResContentType())
							|| isMatchesContentType(MediaType.TEXT_XML_TYPE, testCase.getExpectedResContentType()))
					{
						xmlResponseValidator.validate(gresp, testCase, testCaseReport, context);
					}
					else if(isMatchesContentType(MediaType.TEXT_PLAIN_TYPE, testCase.getExpectedResContentType())
							|| isMatchesContentType(MediaType.TEXT_HTML_TYPE, testCase.getExpectedResContentType()))
					{
						textResponseValidator.validate(gresp, testCase, testCaseReport, context);
					}
					else
					{
						noContentResponseValidator.validate(gresp, testCase, testCaseReport, context);
						if(!noContentResponseValidator.nodeCheckFailed(testCaseReport))   // Δ187b
						testCaseReport.setStatus(TestStatus.Success.status);
					}
				} else {
					soapResponseValidator.validate(gresp, testCase, testCaseReport, context);
				}
				// the validators set Success on their own, so a status mismatch is applied after them
				if(statusError!=null) {
					failStatus(statusError);
				}
				// OA2: the response must honour the OpenAPI operation the case was generated from
				if(testCase.getContract()!=null && !testCase.getContract().trim().isEmpty()) {
					applyContract(gresp);
				}
				if(com.gatf.protocol.graphql.GraphQLCase.active(testCase)) com.gatf.protocol.graphql.GraphQLCase.check(testCase, testCaseReport);   // Δ164: errors, dataNodes
				com.gatf.db.check.DbAssertions.afterResponse(context, testCase, testCaseReport);   // Δ185: dbAssertions (no-op without them)
				
				if(!testCase.isExternalApi() && !testCase.isDisablePostHooks() && testCase.getPostWaitMs()!=null 
						&& testCase.getPostWaitMs()>0) {
					try {
						Thread.sleep(testCase.getPostWaitMs());
					} catch (InterruptedException e1) {
					}
				}
				
				future.complete(testCaseReport);
				
			} catch (Throwable ex) {
				future.completeExceptionally(ex);
			}
		}
		
		/** OA2: status / Content-Type / JSON body against the case's {@code contract} (spec#operation). */
		private void applyContract(GatfResponse gresp) {
			String contract = testCase.getContract().trim();
			String spec = com.gatf.contract.ContractCheck.specFile(contract);
			if(spec.isEmpty()) {
				failContract("contract " + contract + ": no spec file (expected <spec>#<operation>)", null);
				return;
			}
			File f = contractSpecFile(spec);
			if(f==null || !f.isFile()) {
				failContract("contract spec not found: " + spec, null);
				return;
			}
			List<String> cts = gresp.headers(HttpHeaders.CONTENT_TYPE);
			String ct = cts!=null && !cts.isEmpty() ? cts.get(0) : null;
			try {
				com.gatf.contract.ContractCheck.Result cr = com.gatf.contract.ContractCheck.check(com.gatf.contract.SpecDoc.load(f),
						com.gatf.contract.ContractCheck.pointer(contract), gresp.code(), ct, testCaseReport.getResponseContent());
				if(!cr.ok()) {
					failContract(cr.summary(), cr.detail());
				} else if(!cr.notes.isEmpty()) {
					LogManager.getLogger(TestCaseExecutorUtil.class.getSimpleName()).warn(cr.summary());
				}
			} catch (Exception e) {
				failContract("contract spec " + spec + " unreadable: " + e.getMessage(), null);
			}
		}
		
		/** The spec next to the case's .xml, else resolved like any test resource. */
		private File contractSpecFile(String spec) {
			if(testCase.getSourcefileName()!=null) {
				File src = context.getResourceFile(testCase.getSourcefileName());
				if(src!=null && src.getParentFile()!=null && new File(src.getParentFile(), spec).isFile()) {
					return new File(src.getParentFile(), spec);
				}
			}
			return context.getResourceFile(spec);
		}
		
		private void failContract(String message, String detail) {
			if(!TestStatus.Failed.status.equals(testCaseReport.getStatus())) {
				testCaseReport.setFailureReason(TestFailureReason.ContractViolation.status);
			}
			testCaseReport.setStatus(TestStatus.Failed.status);
			String prev = testCaseReport.getError();
			testCaseReport.setError(prev==null || prev.trim().isEmpty() ? message : prev + "; " + message);
			if(detail!=null) {
				String et = testCaseReport.getErrorText();
				testCaseReport.setErrorText(et==null || et.trim().isEmpty() ? detail : et + "\n" + detail);
			}
			testCase.setFailed(true);
		}
		
		private void failStatus(String message) {
			testCaseReport.setStatus(TestStatus.Failed.status);
			testCaseReport.setFailureReason(TestFailureReason.InvalidStatusCode.status);
			String prev = testCaseReport.getError();
			testCaseReport.setError(prev==null || prev.trim().isEmpty() ? message : message + "; " + prev);
			testCase.setFailed(true);
		}
		
		public static boolean isMatchesContentType(MediaType md, String contType) {
			MediaType md2 = MediaType.valueOf(contType);
			return md.getType().equalsIgnoreCase(md2.getType()) && md.getSubtype().equalsIgnoreCase(md2.getSubtype());
		}
	}

	/** Q8: the browser session's Cookie header for this case's URL, when running inside a UI script's api call. */
	private static String browserCookieHeader(TestCase testCase) {
		SessionBridge.Bridge bridge = SessionBridge.current();
		if(bridge==null || testCase.isSoapBase() || testCase.getAurl()==null) return null;
		try {
			String h = bridge.cookieHeader(URI.create(testCase.getAurl()));
			return h==null || h.isEmpty() ? null : h;
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** M5: Authorization from the page's web storage when running inside a UI script and the case sets none. */
	private static String browserAuthorization(TestCase testCase) {
		SessionBridge.Bridge bridge = SessionBridge.current();
		if(bridge==null || testCase.isSoapBase() || testCase.getAurl()==null) return null;
		if(testCase.getHeaders()!=null) {
			for (String k : testCase.getHeaders().keySet()) {
				if(k.equalsIgnoreCase("Authorization")) return null;
			}
		}
		try {
			String a = bridge.authorization(URI.create(testCase.getAurl()));
			return a==null || a.isEmpty() ? null : a;
		} catch (IllegalArgumentException e) {
			return null;
		}
	}

	/** null when {@code expected} is unset (0) or equal to {@code actual}; otherwise the failure message. */
	static String statusMismatch(int expected, int actual) {
		if(expected<=0 || expected==actual) return null;
		return "Expected status code " + expected + " but got " + actual;
	}

	private String getUrl(String baseUrl, String urlPart)
	{
		String fullUrl = baseUrl;
		fullUrl = fullUrl.trim() + "/" + urlPart.trim();
		String parturl = fullUrl.substring(fullUrl.indexOf("://")+3);
		fullUrl = fullUrl.substring(0, fullUrl.indexOf("://")+3) + parturl.replace("//", "/");
		GatfAssert.assertTrue("Testcase URL is not valid " + fullUrl,AcceptanceTestContext.isValidUrl(fullUrl));
		return fullUrl;
	}
	
	public void shutdown()
	{
		// delta-102: the client is shared and long-lived (see sharedClient); closing it here would break other
		// executors using the same settings. Kept as a no-op so existing callers stay valid.
	}

	public boolean isSingleExecutionContext() {
		return singleExecutionContext;
	}

	public void setSingleExecutionContext(boolean singleExecutionContext) {
		this.singleExecutionContext = singleExecutionContext;
	}
}