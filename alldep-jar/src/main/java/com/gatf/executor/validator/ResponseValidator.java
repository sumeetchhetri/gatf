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
package com.gatf.executor.validator;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;

import org.apache.commons.lang3.exception.ExceptionUtils;
import com.gatf.GatfAssert;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfFunctionHandler;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler.ResponseType;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestFailureReason;
import com.gatf.executor.report.TestCaseReport.TestStatus;

import java.net.HttpCookie;
import com.gatf.executor.core.GatfResponse;

/**
 * @author Sumeet Chhetri
 * Defines contract for response level node validations after test case execution
 */
public abstract class ResponseValidator {

	protected abstract Object getInternalObject(TestCaseReport testCaseReport) throws Exception;
	protected abstract ResponseType getType();
	protected abstract String getNodeValue(Object intObj, String node) throws Exception;
	protected abstract List<Map<String, String>> getResponseMappedValue(String expression, String propNames, Object nodeLst) throws Exception;
	protected abstract int getResponseMappedCount(String expression, Object nodeLst) throws Exception;
	
	public boolean hasValidationFunction(String node) {
		return node!=null && node.endsWith("]") && (node.startsWith("#providerValidation[") 
				|| node.startsWith("#liveProviderValidation[") || node.startsWith("#responseHeader[")
				|| node.startsWith("#responseCookie["));
	}
	
	public void doNodeLevelValidation(String lhs, String lhsv, String oper, String rhsv, 
			AcceptanceTestContext context, TestCase testCase, TestCaseReport testCaseReport) {
		if(hasValidationFunction(lhs)) 
		{
			boolean isLiveProvider = lhs.startsWith("#liveProviderValidation[");
			boolean isResponseHeader = lhs.startsWith("#responseHeader[");
			boolean isResponseCookie = lhs.startsWith("#responseCookie[");
			String path = lhs.substring(lhs.indexOf("[")+1, lhs.length()-1);
			if(isResponseHeader)
			{
				GatfAssert.assertTrue("Specified header not found - "+path, testCaseReport.getResHeaders()!=null
						&& testCaseReport.getResHeaders().containsKey(path));
				lhsv = testCaseReport.getResHeaders().get(path).get(0);
			}
			else if(isResponseCookie)
			{
				Map<String, String> cookieMap = context.getWorkflowContextHandler().getCookies(testCase);
				GatfAssert.assertTrue("Specified Cookie not found - "+path, cookieMap!=null
						&& cookieMap.containsKey(path));
				lhsv = cookieMap.get(path);
			}
			else
			{
				String[] pathelements = path.split("\\.");
				if(pathelements.length<3)
				{
					throw new AssertionError("Invalid nomenclature for provider validation node, can have only 3 elements) - " + lhs);
				}
				List<Map<String, String>> provData = null;
				context.assertProviderEnabled(pathelements[0]); // Δ232
				if(isLiveProvider)
					provData = context.getLiveProviderData(pathelements[0], testCase);
				else
					provData = context.getProviderTestDataMap(pathelements[0]);
				GatfAssert.assertNotNull("Provider not found - " + pathelements[0], provData);
				int index = -1;
				try {
					index = Integer.parseInt(pathelements[1]);
				} catch (Exception e) {
					GatfAssert.assertNotNull("Provider index has to be a number - " + pathelements[1], null);
				}
				GatfAssert.assertTrue("Specified index is outside provider data range - "+pathelements[1], 
						index>=0 && index<provData.size());
				Map<String, String> row = provData.get(index);
				GatfAssert.assertNotNull("Provider row not found - " + index, row);
				GatfAssert.assertTrue("Specified provider property not found - "+pathelements[2], row.containsKey(pathelements[2]));
				lhsv = row.get(pathelements[2]);
			}
		}
		compare(lhsv, oper, rhsv, lhs);
	}
	
	private void compare(String lhsv, String oper, String rhsv, String lhs)
	{
		if(oper.equals("==")) {
			GatfAssert.assertEquals("Node validation failed for " + lhs, lhsv, rhsv);
		} else if(oper.equals("<")) {
			GatfAssert.assertTrue("Node validation failed for " + lhs, lhsv.compareTo(rhsv)==-1);
		} else if(oper.equals(">")) {
			GatfAssert.assertTrue("Node validation failed for " + lhs, lhsv.compareTo(rhsv)==1);
		} else if(oper.equals("<=")) {
			GatfAssert.assertTrue("Node validation failed for " + lhs, lhsv.compareTo(rhsv)==-1 || lhsv.compareTo(rhsv)==0);
		} else if(oper.equals(">=")) {
			GatfAssert.assertTrue("Node validation failed for " + lhs, lhsv.compareTo(rhsv)==1 || lhsv.compareTo(rhsv)==0);
		} else if(oper.equals("!=")) {
			GatfAssert.assertTrue("Node validation failed for " + lhs, !lhsv.equals(rhsv));
		} else if(oper.equals("regex")) {
			GatfAssert.assertTrue("Regex validation failed for " + lhs, lhsv.matches(rhsv));
		} else if(oper.equals("startswith")) {
			GatfAssert.assertTrue("Node validation failed for " + lhs, lhsv.startsWith(rhsv));
		} else if(oper.equals("endswith")) {
			GatfAssert.assertTrue("Node validation failed for " + lhs, lhsv.endsWith(rhsv));
		} else if(oper.equals("contains")) {
			GatfAssert.assertTrue("Node validation failed for " + lhs, lhsv.contains(rhsv));
		}
	}
	
	public List<String> getNodeProperties(String node)
	{
		return getNodeProperties(node, false);
	}
	
	/**
	 * Δ187b: splits {@code path[,operator[,value]]}. With {@code keepValueCommas} the value is everything after the
	 * second comma ({@code csv,==,a,b} compares with {@code a,b}); without it (the legacy split) it stops at the next
	 * comma.
	 */
	public List<String> getNodeProperties(String node, boolean keepValueCommas)
	{
		List<String> nodeProps = new ArrayList<String>();
		if(node.indexOf(",")!=-1)
		{
			nodeProps.add(node.substring(0, node.indexOf(",")));//The attributeName or validation function
			node = node.substring(node.indexOf(",")+1);
			if(node.indexOf(",")!=-1)
			{
				nodeProps.add(node.substring(0, node.indexOf(",")));//The value to compare or the comprarison function
				node = node.substring(node.indexOf(",")+1);
				if(node.indexOf(",")!=-1 && !keepValueCommas)
				{
					nodeProps.add(node.substring(0, node.indexOf(",")));//The value to compare
					node = node.substring(node.indexOf(",")+1);
				}
				else
					nodeProps.add(node);//The value to compare
			}
			else
				nodeProps.add(node);//The value to compare
		}
		else
		{
			nodeProps.add(node);//The attributeName
		}
		
		GatfAssert.assertTrue("Invalid node properties specified", nodeProps.size()<=3);
		if(nodeProps.size()==3)
		{
			GatfAssert.assertTrue("Invalid comparison operator specified, only one of (<, >, <=, >= , ==, !=, " +
					"regex, startswith, endswith, contains) allowed", isValidOperator(nodeProps.get(1)));
		}
		if(nodeProps.size()==2)
        {
            GatfAssert.assertTrue("Invalid comparison operator specified isnull, isnotnull isblank or isnotblank allowed", isValidOperator(nodeProps.get(1)));
        }
		return nodeProps;
	}
	
	private boolean isValidOperator(String oper)
	{
		return oper.equals("<") || oper.equals(">") || oper.equals("<=") || oper.equals(">=") || oper.equals("==") ||
				 oper.equals("!=") || oper.equals("regex") || oper.equals("startswith") || oper.equals("endswith") || 
				 oper.equals("contains") || oper.equals("isnull") || oper.equals("isblank") || 
				 oper.equals("isnotnull") || oper.equals("isnotblank");
	}
	
	public static String getXMLNodeValue(Node node)
	{
	    String xmlValue = null;
	    try
        {
	        if(node.getNodeType()==Node.TEXT_NODE 
	                || node.getNodeType()==Node.CDATA_SECTION_NODE)
	        {
	            xmlValue = node.getNodeValue();
	        }
	        else if(node.getNodeType()==Node.ATTRIBUTE_NODE)
	        {
	            xmlValue = ((Attr)node).getValue();
	        }
	        else if(node.getNodeType()==Node.ELEMENT_NODE
	                && node.getChildNodes().getLength()>=1
	                && (node.getFirstChild().getNodeType()==Node.TEXT_NODE
	                || node.getFirstChild().getNodeType()==Node.CDATA_SECTION_NODE))
	        {
	            xmlValue = node.getFirstChild().getNodeValue();
	        }
        }
        catch (Exception e)
        {
        }
	    return xmlValue;
	}
	
	protected NodeList getNodeByXpath(String xpathStr, Document xmlDocument) throws XPathExpressionException
	{
		xpathStr = xpathStr.replaceAll("\\.", "\\/");
		if(xpathStr.charAt(0)!='/')
			xpathStr = "/" + xpathStr;
		XPath xPath =  XPathFactory.newInstance().newXPath();
		NodeList xmlNodeList = (NodeList) xPath.compile(xpathStr).evaluate(xmlDocument, XPathConstants.NODESET);
		return xmlNodeList;
	}
	
	/** Δ187b: system property that restores the pre-Δ187b exists-only check for plain-path entries. */
	public static final String LEGACY_EXISTS_ONLY_PROP = "gatf.assert.legacyExistsOnly";
	
	/**
	 * Δ187b: true when {@code -Dgatf.assert.legacyExistsOnly=true} is set or the config's
	 * {@code assertLegacyExistsOnly} is true. Default false: plain-path entries compare their value.
	 */
	public static boolean legacyExistsOnly(GatfExecutorConfig config)
	{
		if(Boolean.parseBoolean(System.getProperty(LEGACY_EXISTS_ONLY_PROP))) return true;
		return config!=null && Boolean.TRUE.equals(config.getAssertLegacyExistsOnly());
	}
	
	private static boolean isUnaryOperator(String oper)
	{
		return oper.equals("isnull") || oper.equals("isnotnull") || oper.equals("isblank") || oper.equals("isnotblank");
	}
	
	/**
	 * Δ187b: one {@code expectedNodes} entry. {@code path} must resolve to a non-null value; {@code path,unaryOp}
	 * tests the value (null when the node is missing); {@code path,op,value} resolves the node, which must exist,
	 * and compares it. {@code path} is a JSON path / XPath / form key or a {@code #responseHeader[..]},
	 * {@code #responseCookie[..]}, {@code #providerValidation[..]} or {@code #liveProviderValidation[..]} function.
	 */
	protected void validateNode(String node, Object intObj, AcceptanceTestContext context, TestCase testCase,
			TestCaseReport testCaseReport) throws Exception
	{
		List<String> nodeProps = getNodeProperties(node, true);
		String lhs = nodeProps.get(0);
		if(nodeProps.size()==1) {
			String nodeVal = resolveNodeValue(lhs, intObj, context, testCase, testCaseReport, true);
			GatfAssert.assertNotNull("Expected Node value for " + lhs + " is null", nodeVal);
			return;
		}
		String oper = nodeProps.get(1);
		if(isUnaryOperator(oper)) {
			GatfAssert.assertTrue("Operator " + oper + " takes no value - " + lhs, nodeProps.size()==2);
			String nodeVal = resolveNodeValue(lhs, intObj, context, testCase, testCaseReport, false);
			checkUnary(nodeVal, oper, lhs);
			return;
		}
		GatfAssert.assertTrue("No value to compare given for " + lhs + " (" + oper + ")", nodeProps.size()==3);
		String nodeVal = resolveNodeValue(lhs, intObj, context, testCase, testCaseReport, true);
		GatfAssert.assertNotNull("Expected Node value for " + lhs + " is null", nodeVal);
		compareValues(nodeVal, oper, nodeProps.get(2), lhs);
	}
	
	/**
	 * Δ187b: the value of {@code lhs}: a validation function or a path read by this validator's
	 * {@link #getNodeValue}. With {@code strict}, a missing header, cookie or provider property fails;
	 * otherwise it reads as null. A malformed provider reference always fails.
	 */
	protected String resolveNodeValue(String lhs, Object intObj, AcceptanceTestContext context, TestCase testCase,
			TestCaseReport testCaseReport, boolean strict) throws Exception
	{
		if(!hasValidationFunction(lhs)) {
			return getNodeValue(intObj, lhs);
		}
		String path = lhs.substring(lhs.indexOf("[")+1, lhs.length()-1);
		if(lhs.startsWith("#responseHeader[")) {
			Map<String, List<String>> headers = testCaseReport.getResHeaders();
			boolean found = headers!=null && headers.containsKey(path) && headers.get(path)!=null && !headers.get(path).isEmpty();
			if(strict) GatfAssert.assertTrue("Specified header not found - "+path, found);
			return found?headers.get(path).get(0):null;
		}
		if(lhs.startsWith("#responseCookie[")) {
			Map<String, String> cookieMap = context.getWorkflowContextHandler().getCookies(testCase);
			boolean found = cookieMap!=null && cookieMap.containsKey(path);
			if(strict) GatfAssert.assertTrue("Specified Cookie not found - "+path, found);
			return found?cookieMap.get(path):null;
		}
		String[] pathelements = path.split("\\.");
		if(pathelements.length<3)
		{
			throw new AssertionError("Invalid nomenclature for provider validation node, can have only 3 elements) - " + lhs);
		}
		context.assertProviderEnabled(pathelements[0]); // Δ232
		List<Map<String, String>> provData = lhs.startsWith("#liveProviderValidation[")
				? context.getLiveProviderData(pathelements[0], testCase)
				: context.getProviderTestDataMap(pathelements[0]);
		GatfAssert.assertNotNull("Provider not found - " + pathelements[0], provData);
		int index = -1;
		try {
			index = Integer.parseInt(pathelements[1]);
		} catch (Exception e) {
			GatfAssert.fail("Provider index has to be a number - " + pathelements[1]);
		}
		GatfAssert.assertTrue("Specified index is outside provider data range - "+pathelements[1], 
				index>=0 && index<provData.size());
		Map<String, String> row = provData.get(index);
		GatfAssert.assertNotNull("Provider row not found - " + index, row);
		if(strict) GatfAssert.assertTrue("Specified provider property not found - "+pathelements[2], row.containsKey(pathelements[2]));
		return row.get(pathelements[2]);
	}
	
	/**
	 * Δ187b: isnull / isnotnull test for a missing or null value; isblank / isnotblank need a value and test
	 * whether it is empty after trimming.
	 */
	static void checkUnary(String nodeVal, String oper, String lhs)
	{
		String shown = nodeVal==null?"null":"<" + com.gatf.secret.Redactor.mask(nodeVal) + ">";
		boolean ok;
		if(oper.equals("isnull")) {
			ok = nodeVal==null;
		} else if(oper.equals("isnotnull")) {
			ok = nodeVal!=null;
		} else if(oper.equals("isblank")) {
			ok = nodeVal!=null && nodeVal.trim().isEmpty();
		} else {
			ok = nodeVal!=null && !nodeVal.trim().isEmpty();
		}
		if(!ok) GatfAssert.fail("Node validation failed for " + lhs + " (" + oper + "), but was:" + shown);
	}
	
	/**
	 * Δ187b: compares a node's value with the expected value. {@code ==} and {@code !=} compare text, or numbers when both
	 * sides are numbers;
	 * {@code <}, {@code >}, {@code <=} and {@code >=} compare numerically when both sides are numbers and as strings
	 * otherwise; {@code regex} matches the whole value. Both values are masked in the message.
	 */
	static void compareValues(String actual, String oper, String expected, String lhs)
	{
		boolean ok;
		if(oper.equals("==")) {
			ok = sameValue(actual, expected);
		} else if(oper.equals("!=")) {
			ok = !sameValue(actual, expected);
		} else if(oper.equals("<")) {
			ok = order(actual, expected)<0;
		} else if(oper.equals(">")) {
			ok = order(actual, expected)>0;
		} else if(oper.equals("<=")) {
			ok = order(actual, expected)<=0;
		} else if(oper.equals(">=")) {
			ok = order(actual, expected)>=0;
		} else if(oper.equals("regex")) {
			try {
				ok = actual.matches(expected);
			} catch (java.util.regex.PatternSyntaxException e) {
				throw new AssertionError("Invalid regex for " + lhs + " - " + e.getDescription());
			}
		} else if(oper.equals("startswith")) {
			ok = actual.startsWith(expected);
		} else if(oper.equals("endswith")) {
			ok = actual.endsWith(expected);
		} else if(oper.equals("contains")) {
			ok = actual.contains(expected);
		} else {
			throw new AssertionError("Invalid comparison operator specified - " + oper);
		}
		if(!ok) {
			String msg = "Node validation failed for " + lhs + " (" + oper + " <" + expected + ">), but was:<" + actual + ">";
			GatfAssert.fail(com.gatf.secret.Redactor.mask(msg));
		}
	}
	
	/** Δ187b: equal text, or equal numbers when both sides parse as numbers (JSON reads 1.50 as 1.5 and 1e3 as 1000.0). */
	static boolean sameValue(String actual, String expected)
	{
		if(actual.equals(expected)) return true;
		try {
			return new java.math.BigDecimal(actual.trim()).compareTo(new java.math.BigDecimal(expected.trim()))==0;
		} catch (NumberFormatException e) {
			return false;
		}
	}
	
	/** Δ187b: numeric order when both sides parse as numbers, else string order. */
	static int order(String actual, String expected)
	{
		try {
			return new java.math.BigDecimal(actual.trim()).compareTo(new java.math.BigDecimal(expected.trim()));
		} catch (NumberFormatException e) {
			return actual.compareTo(expected);
		}
	}
	
	public void validate(GatfResponse response, TestCase testCase, TestCaseReport testCaseReport, AcceptanceTestContext context)
	{
		try
		{
			Object intObj = getInternalObject(testCaseReport);
			// Δ187: store this response's cookies first, so #responseCookie[..] checks and captures see them
			List<HttpCookie> cookies = context.getWorkflowContextHandler().storeCookies(testCase, response.headers("Set-Cookie"));
			if(intObj!=null && testCase.getAexpectedNodes()!=null && !testCase.getAexpectedNodes().isEmpty())
			{
				// Δ187b: plain paths now compare their value; gatf.assert.legacyExistsOnly=true restores exists-only
				boolean legacy = legacyExistsOnly(context.getGatfExecutorConfig());
				for (String node : testCase.getAexpectedNodes()) {
					if(!legacy) {
						validateNode(node, intObj, context, testCase, testCaseReport);
						continue;
					}
					List<String> nodeProps = getNodeProperties(node);
					
					String nodeVal = null;
					if(nodeProps.size()==2 && nodeProps.get(1).equalsIgnoreCase("isnull")) {
                        GatfAssert.assertNull("Expected Node value for " + nodeProps.get(0) + " is null", nodeVal); 
                    } else if(nodeProps.size()==2 && nodeProps.get(1).equalsIgnoreCase("isblank")) {
                        GatfAssert.assertTrue("Expected Node value for " + nodeProps.get(0) + " is blank", nodeVal!=null && nodeVal.trim().isEmpty());
                    } else if(nodeProps.size()==2 && nodeProps.get(1).equalsIgnoreCase("isnotnull")) {
                        GatfAssert.assertNotNull("Expected Node value for " + nodeProps.get(0) + " is not null", nodeVal); 
                    } else if(nodeProps.size()==2 && nodeProps.get(1).equalsIgnoreCase("isnotblank")) {
                        GatfAssert.assertFalse("Expected Node value for " + nodeProps.get(0) + " is not blank", nodeVal!=null && nodeVal.trim().isEmpty());
                    } else if(nodeProps.size()==1 || !hasValidationFunction(nodeProps.get(0))) {
						nodeVal = getNodeValue(intObj, nodeProps.get(0));
						GatfAssert.assertNotNull("Expected Node value for " + nodeProps.get(0) + " is null", nodeVal);
					}  else if(nodeProps.size()>1) {
						String lhs = nodeProps.get(0);
						String lhsv = nodeVal;
						String oper = nodeProps.size()>2?nodeProps.get(1):"==";
						String rhsv = nodeProps.get(nodeProps.size()-1);
						doNodeLevelValidation(lhs, lhsv, oper, rhsv, context, testCase, testCaseReport);
					}
				}
			}
			
			// Δ231: every case without a data provider (rows are checked by the scenario executor); was repeatScenarios==null,
			// which a case run outside the executor keeps as the model's default empty list
			if(LogicalValidations.checkedByValidator(testCase))
			{
				validateLogicalConditions(testCase, context, null);
			}
			
			extractWorkflowVariables(testCase, testCaseReport, intObj, context);
			
			boolean authEnabled = testCase.isServerApiAuth()?context.getGatfExecutorConfig().isServerLogsApiAuthEnabled()
					:context.getGatfExecutorConfig().isAuthEnabled();
			String authUrl = testCase.isServerApiAuth()?testCase.getUrl():context.getGatfExecutorConfig().getAuthUrl();
			String[] authExtractAuthParams = testCase.isServerApiAuth()?context.getGatfExecutorConfig().getServerApiAuthExtractAuthParams()
					:context.getGatfExecutorConfig().getAuthExtractAuthParams();
			
			if(authEnabled && authUrl.equals(testCase.getUrl())) {
				String identifier = null;
				String authext = "";
				if(authExtractAuthParams[1].equalsIgnoreCase("cookie")) {
					authext = "cookie ";
					for (HttpCookie cookie : cookies) {
						if(authExtractAuthParams[0].equals(cookie.getName()))
						{
							identifier = cookie.getValue();
							break;
						}
					}
				} else if(authExtractAuthParams[1].equalsIgnoreCase("header")) {
					authext = "header ";
					identifier = response.header(authExtractAuthParams[0]);
				} else {
					authext = "response-content ";
					identifier = getNodeValue(intObj, authExtractAuthParams[0]);
				}
				GatfAssert.assertNotNull("Authentication token not found for "+ authext + "(" + authExtractAuthParams[0] + ")", identifier);
				context.setSessionIdentifier(identifier, testCase);
				context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase).put(authExtractAuthParams[2], identifier);
				GatfAssert.assertNotNull("Authentication token is null", context.getSessionIdentifier(testCase));
			}
			testCaseReport.setStatus(TestStatus.Success.status);
		} catch (AssertionError e) {
			testCaseReport.setStatus(TestStatus.Failed.status);
			testCaseReport.setFailureReason(TestFailureReason.NodeValidationFailed.status);
			testCaseReport.setError(e.getMessage());
			testCaseReport.setErrorText(ExceptionUtils.getStackTrace(e));
			if(e.getMessage()==null && testCaseReport.getErrorText()!=null && testCaseReport.getErrorText().indexOf("\n")!=-1) {
				testCaseReport.setError(testCaseReport.getErrorText().substring(0, testCaseReport.getErrorText().indexOf("\n")));
			}
			if(e instanceof LogicalValidations.Failure) {
				logicalValidationFailed(testCaseReport);   // Δ231
			}
			e.printStackTrace();
		} catch (Throwable e) {
			testCaseReport.setStatus(TestStatus.Failed.status);
			testCaseReport.setFailureReason(TestFailureReason.Exception.status);
			testCaseReport.setError(e.getMessage());
			testCaseReport.setErrorText(ExceptionUtils.getStackTrace(e));
			if(e.getMessage()==null && testCaseReport.getErrorText()!=null && testCaseReport.getErrorText().indexOf("\n")!=-1) {
				testCaseReport.setError(testCaseReport.getErrorText().substring(0, testCaseReport.getErrorText().indexOf("\n")));
			}
			e.printStackTrace();
		}
	}
	
	public static void validateLogicalConditions(TestCase testCase, AcceptanceTestContext context, Map<String, String> smap)
	{
		if(testCase.getLogicalValidations()!=null && !testCase.getLogicalValidations().isEmpty())
		{
			for (String node : testCase.getLogicalValidations()) {
				boolean validationResult = context.getWorkflowContextHandler().velocityValidate(testCase, node, smap, context);
				if(!validationResult) {
					// Δ231: name the expression and the values it saw (the scope velocityValidate evaluates in), masked
					Map<String, String> scope = context.getWorkflowContextHandler().getGlobalSuiteAndTestLevelParameters(testCase, null, -3);
					if(smap!=null) {
						scope.putAll(smap);
					}
					throw new LogicalValidations.Failure(LogicalValidations.failureMessage(node, scope));
				}
			}
		}
	}
	
	/** Δ231: a logical validation failed this report inside {@link #validate}; subclasses whose caller may overwrite the status record it. */
	protected void logicalValidationFailed(TestCaseReport testCaseReport) {
	}
	
	public boolean hasWorkflowFunction(String node) {
		return node!=null && node.endsWith("]") && (node.startsWith("#responseMappedValue[") 
				|| node.startsWith("#responseMappedCount[") || node.startsWith("#responseHeader[")
				|| node.startsWith("#responseCookie["));
	}
	
	public void extractWorkflowVariables(TestCase testCase, TestCaseReport testCaseReport, Object intObj, 
			AcceptanceTestContext context) throws Exception
	{
		if(testCase.getWorkflowContextParameterMap()!=null && !testCase.getWorkflowContextParameterMap().isEmpty())
		{
			for (Map.Entry<String, String> entry : testCase.getWorkflowContextParameterMap().entrySet()) {
				String nodeName = entry.getValue().trim();
				if(nodeName.startsWith("#responseHeader[") && nodeName.endsWith("]"))
				{
					String path = nodeName.substring(nodeName.indexOf("[")+1, nodeName.length()-1);
					GatfAssert.assertTrue("Specified header not found - "+path, testCaseReport.getResHeaders()!=null
							&& testCaseReport.getResHeaders().containsKey(path));
					String nodeValue = testCaseReport.getResHeaders().get(path).get(0);
					GatfAssert.assertNotNull("Workflow json variable " + entry.getValue() +" is null", nodeValue);
					context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase).put(entry.getKey(), nodeValue);
				} else if(nodeName.startsWith("#responseCookie[") && nodeName.endsWith("]")) {
					String path = nodeName.substring(nodeName.indexOf("[")+1, nodeName.length()-1);
					Map<String, String> cookieMap = context.getWorkflowContextHandler().getCookies(testCase);
					GatfAssert.assertTrue("Specified Cookie not found - "+path, cookieMap!=null && cookieMap.containsKey(path));
					String nodeValue = cookieMap.get(path);
					GatfAssert.assertNotNull("Workflow json variable " + entry.getValue() +" is null", nodeValue);
					context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase).put(entry.getKey(), nodeValue);
				} else if(nodeName.startsWith("#responseMappedValue[") && nodeName.endsWith("]")) {
					nodeName = nodeName.substring(nodeName.indexOf("[")+1, nodeName.length()-1);
					
					String propNames = nodeName.substring(nodeName.indexOf(" ")+1).trim();
					String path = nodeName.substring(0, nodeName.indexOf(" ")).trim();

					List<Map<String, String>> nodeValues = getResponseMappedValue(path, propNames, intObj);
					
					if(!propNames.endsWith("*")) {
						String[] props = propNames.split(",");
						for (Map<String, String> nodeV : nodeValues) {
							for (String propName : props) {
								if(!nodeV.containsKey(propName)) {
									nodeV.remove(propName);
								}
							}
						}
					}
					context.getWorkflowContextHandler().getSuiteWorkflowScnearioContext(testCase).put(entry.getKey(), nodeValues);
					GatfAssert.assertNotNull("Workflow json mapping variable " + nodeName +" is null", nodeValues);
				} else if(nodeName.startsWith("#responseMappedCount[") && nodeName.endsWith("]")) {
					nodeName = nodeName.substring(nodeName.indexOf("[")+1, nodeName.length()-1);

					int responseCount = getResponseMappedCount(nodeName, intObj);
					List<Map<String, String>> jsonValues = new ArrayList<Map<String, String>>();
					for (int i = 0; i < responseCount; i++) {
						Map<String, String> row = new HashMap<String, String>();
						row.put("index", (i+1)+"");
						jsonValues.add(row);
					}
					context.getWorkflowContextHandler().getSuiteWorkflowScnearioContext(testCase).put(entry.getKey(), jsonValues);
					GatfAssert.assertNotNull("Workflow json mapping variable " + entry.getValue() +" is null", jsonValues);
				} else if(nodeName.startsWith("#")) {
					String jsonValue = GatfFunctionHandler.handleFunction(nodeName.substring(1));
					GatfAssert.assertNotNull("Workflow function " + entry.getValue() +" is not valid, only " +
							"one of alpha, alphanum, number, boolean, float" +
							" -number, +number, date(format) and date(format (-|+) value(unit)) allowed", jsonValue);
					context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase).put(entry.getKey(), jsonValue);
				} else {
					String nodeValue = null;
					try {
						nodeValue = getNodeValue(intObj, nodeName);
					} catch (Exception e) {
						throw new AssertionError("Workflow json variable " + nodeName + " not found");
					}
					GatfAssert.assertNotNull("Workflow json variable " + entry.getValue() +" is null", nodeValue);
					context.getWorkflowContextHandler().getSuiteWorkflowContext(testCase).put(entry.getKey(), nodeValue);
				}
			}
		}
	}
}
