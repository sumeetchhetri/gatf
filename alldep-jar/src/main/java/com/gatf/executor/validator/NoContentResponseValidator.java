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

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.apache.commons.lang3.exception.ExceptionUtils;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfResponse;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler.ResponseType;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestFailureReason;
import com.gatf.executor.report.TestCaseReport.TestStatus;

/**
 * @author Sumeet Chhetri
 * The validator that handles cases where there is no content-type header set in response after test case execution
 */
public class NoContentResponseValidator extends ResponseValidator {

	// Δ187b: reports whose expectedNodes failed here; the executor must not overwrite their status with Success
	private final Map<TestCaseReport, Boolean> nodeFailures = Collections.synchronizedMap(new WeakHashMap<TestCaseReport, Boolean>());
	
	protected Object getInternalObject(TestCaseReport testCaseReport) throws Exception {
		return null;
	}
	
	/**
	 * Δ187b: a response without a body still checks its {@code expectedNodes}: header, cookie and provider entries
	 * are validated as for any response, and a body path with an operator fails (there is no body to read it from;
	 * {@code path,isnull} passes). A bare body path is still ignored, as before. Then captures run as before.
	 * With {@code gatf.assert.legacyExistsOnly} every entry is ignored, as before Δ187b.
	 */
	@Override
	public void validate(GatfResponse response, TestCase testCase, TestCaseReport testCaseReport, AcceptanceTestContext context)
	{
		if(!legacyExistsOnly(context.getGatfExecutorConfig()) && testCase.getAexpectedNodes()!=null) {
			try {
				// cookies of this response must be visible to #responseCookie[..] (super.validate stores them again: idempotent)
				context.getWorkflowContextHandler().storeCookies(testCase, response.headers("Set-Cookie"));
				for (String node : testCase.getAexpectedNodes()) {
					List<String> nodeProps = getNodeProperties(node, true);
					if(nodeProps.size()==1 && !hasValidationFunction(nodeProps.get(0))) continue;
					validateNode(node, null, context, testCase, testCaseReport);
				}
			} catch (Throwable e) {
				boolean assertion = e instanceof AssertionError;
				testCaseReport.setStatus(TestStatus.Failed.status);
				testCaseReport.setFailureReason(assertion?TestFailureReason.NodeValidationFailed.status:TestFailureReason.Exception.status);
				testCaseReport.setError(e.getMessage());
				testCaseReport.setErrorText(ExceptionUtils.getStackTrace(e));
				nodeFailures.put(testCaseReport, Boolean.TRUE);
				return;
			}
		}
		super.validate(response, testCase, testCaseReport, context);
	}
	
	/** Δ231: the executor sets Success after this validator unless {@link #nodeCheckFailed} says otherwise. */
	@Override
	protected void logicalValidationFailed(TestCaseReport testCaseReport) {
		nodeFailures.put(testCaseReport, Boolean.TRUE);
	}
	
	/** Δ187b + Δ231: true (once) when {@link #validate} failed this report on an expectedNodes entry or a logical validation. */
	public boolean nodeCheckFailed(TestCaseReport testCaseReport) {
		return nodeFailures.remove(testCaseReport)!=null;
	}

	protected ResponseType getType() {
		return ResponseType.NONE;
	}

	protected String getNodeValue(Object intObj, String node) throws Exception {
		return null;
	}

	protected List<Map<String, String>> getResponseMappedValue(
			String expression, String propNames, Object nodeLst)
			throws Exception {
		return null;
	}

	protected int getResponseMappedCount(
			String expression, Object nodeLst) throws Exception {
		return -1;
	}
}
