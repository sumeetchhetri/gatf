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
package com.gatf.executor.dataprovider;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.gatf.GatfAssert;
import com.gatf.db.DbConfig;
import com.gatf.db.DbMask;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbValues;
import com.gatf.db.JdbcDbProvider;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.TestCase;

/**
 * @author Sumeet Chhetri
 * The database test case data provider implementation
 *
 * Δ184: a thin adapter over {@link JdbcDbProvider} (the DbProvider SPI). The config (4 args: jdbcUrl, jdbcDriver,
 * dbUserName, dbPassword, plus the optional 5th profiler type) is unchanged. What changed:
 * - values in {@code :name} markers are bound from workflow variables through a PreparedStatement
 *   ({@code ${...}} splicing still works, but is unsafe for values);
 * - any query/statement failure throws (a {@link com.gatf.db.DbException}, an AssertionError) with the cause;
 * - every column type maps (UUID, JSON, ARRAY, CLOB, BLOB, ...); the pool validates, waits and closes;
 * - the URL and password are masked in every log line and error.
 */
public class SQLDatabaseTestDataSource extends TestDataSource {

	private Logger logger = LogManager.getLogger(SQLDatabaseTestDataSource.class.getSimpleName());

	private volatile JdbcDbProvider provider;

	private int queryTimeoutSec;

	public void init() {
		if(args==null || args.length==0) {
			throw new AssertionError("No arguments passed to the DatabaseProvider");
		}

		if(args.length<4) {
			throw new AssertionError("All 4 arguments, namely jdbcUrl, jdbcDriver, dbUserName and" +
					"dbPassword are mandatory for DatabaseProvider");
		}

		GatfAssert.assertNotNull("jdbcUrl cannot be empty", args[0]);
		GatfAssert.assertNotNull("jdbcDriver cannot be empty", args[1]);
		GatfAssert.assertNotNull("dbUserName cannot be empty", args[2]);
		GatfAssert.assertNotNull("dbPassword cannot be empty", args[3]);

		// Δ185: ${secret:...} refs in the URL, user and password resolve here (and are masked everywhere, Δ174)
		String jdbcUrl = com.gatf.secret.Secrets.expand(args[0].trim());
		String jdbcDriver = args[1].trim();
		String dbUserName = com.gatf.secret.Secrets.expand(args[2].trim());
		String dbPassword = com.gatf.secret.Secrets.expand(args[3].trim());

		GatfAssert.assertFalse("jdbcUrl cannot be empty", jdbcUrl.isEmpty());
		GatfAssert.assertFalse("jdbcDriver cannot be empty", jdbcDriver.isEmpty());
		GatfAssert.assertFalse("dbUserName cannot be empty", dbUserName.isEmpty());

		DbConfig cfg = DbConfig.builder(getDataSourceName())
				.url(jdbcUrl).driverClass(jdbcDriver).user(dbUserName).password(dbPassword)
				.poolSize(poolSize).maxWaitMs(newResourceCheckoutTimeMs).queryTimeoutSec(queryTimeoutSec)
				.classLoader(getProjectClassLoader())
				.build();

		StringBuilder build = new StringBuilder();
		build.append("DatabaseTestDataSource configuration [\n");
		build.append(String.format("jdbcUrl is %s\n", cfg.maskedUrl()));
		build.append(String.format("jdbcDriver is %s\n", jdbcDriver));
		build.append(String.format("dbUserName is %s\n", dbUserName));
		build.append(String.format("dbPassword is %s]", dbPassword.isEmpty() ? "" : DbMask.MASK));
		logger.info(build.toString());

		JdbcDbProvider p = new JdbcDbProvider();
		p.open(cfg);
		provider = p;
	}

	public void destroy() {
		if(provider!=null) {
			provider.close();
			provider = null;
		}
		logger.info("Releasing connections....");
	}

	@Override
	public DbProvider getDbProvider() {
		return provider;
	}

	public int getQueryTimeoutSec() {
		return queryTimeoutSec;
	}

	public void setQueryTimeoutSec(int queryTimeoutSec) {
		this.queryTimeoutSec = queryTimeoutSec;
	}

	public List<Map<String, String>> provide(String queryStr, String vars, AcceptanceTestContext context) {
		return provide(queryStr, vars, context, null);
	}

	/** Δ184: as {@link #provide(String, String, AcceptanceTestContext)}, binding {@code :name} from {@code binds}. */
	public List<Map<String, String>> provide(String queryStr, String vars, AcceptanceTestContext context, Function<String, Optional<Object>> binds) {
		GatfTestDataProvider provider = new GatfTestDataProvider();
		provider.setQueryStr(queryStr);
		provider.setProviderProperties(vars);
		return provide(provider, context, binds);
	}

	public List<Map<String, String>> provide(GatfTestDataProvider provider, AcceptanceTestContext context) {
		return provide(provider, context, workflowBinds(context, null));
	}
	
	/** Δ184: a config provider with {@code :name} binds from {@code binds} (live providers pass the test case's variables). */
	public List<Map<String, String>> provide(GatfTestDataProvider provider, AcceptanceTestContext context, Function<String, Optional<Object>> binds) {
		GatfAssert.assertNotNull("queryString cannot be empty", provider.getQueryStr());
		GatfAssert.assertNotNull("variableNames cannot be empty", provider.getProviderProperties());

		String queryStr = provider.getQueryStr();
		String providerProperties = provider.getProviderProperties();

		GatfAssert.assertFalse("queryString cannot be empty", queryStr.trim().isEmpty());

		List<String> variableNamesArr = new ArrayList<String>();
		for (String varName : providerProperties.split(",")) {
			if(!varName.trim().isEmpty()) {
				variableNamesArr.add(varName);
			}
		}
		GatfAssert.assertTrue("need to define at-least a single variable name",
				!providerProperties.isEmpty() && providerProperties.split(",").length>0 && variableNamesArr.size()>0);

		StringBuilder build = new StringBuilder();
		build.append("Provider configuration [\n");
		build.append(String.format("dataSource name is %s\n", getDataSourceName()));
		build.append(String.format("queryString is %s\n", DbMask.mask(queryStr)));
		build.append(String.format("variableNames is %s]", providerProperties));
		logger.info(build.toString());

		DbQuery q = DbQuery.of(queryStr).named(binds).strict(false).asText(true).build();
		return open().query(q).toVarsByPosition(variableNamesArr);
	}

	/**
	 * Runs a hook/{@code #dsq} statement of any kind (DDL, DML, a query). Δ184: returns true when it ran without error,
	 * whatever the affected row count, and throws on error; it used to return {@code updateCount>0} and skip any text
	 * starting with "select ".
	 */
	public boolean execute(String queryStr) {
		// hooks: :name binds global/suite workflow variables
		return execute(queryStr, workflowBinds(getContext(), null));
	}

	/** Δ184: as {@link #execute(String)}, binding {@code :name} from {@code binds}. */
	public boolean execute(String queryStr, Function<String, Optional<Object>> binds) {
		GatfAssert.assertNotNull("queryString cannot be empty", queryStr);
		GatfAssert.assertFalse("queryString cannot be empty", queryStr.isEmpty());

		StringBuilder build = new StringBuilder();
		build.append("DataSourceHook configuration [\n");
		build.append(String.format("dataSource name is %s\n", getDataSourceName()));
		build.append(String.format("queryString is %s]", DbMask.mask(queryStr)));
		logger.info(build.toString());

		open().execute(DbQuery.of(queryStr).named(binds).strict(false).build());
		return true;
	}

	private JdbcDbProvider open() {
		JdbcDbProvider p = provider;
		if(p==null) {
			throw new AssertionError("Data source " + getDataSourceName() + " is not initialised (init failed or it was destroyed)");
		}
		return p;
	}

	/**
	 * Δ184: {@code :name} binds for config-defined providers and hooks: with a test case, its variables (global, suite
	 * for its simulation, carried-over); without one, global and suite-level variables.
	 */
	public static Function<String, Optional<Object>> workflowBinds(AcceptanceTestContext context, TestCase testCase) {
		if(context==null || context.getWorkflowContextHandler()==null) return null;
		return name -> {
			Map<String, String> vars;
			try {
				vars = context.getWorkflowContextHandler().getGlobalSuiteAndTestLevelParameters(testCase, null, testCase==null ? 0 : -3);
			} catch (RuntimeException e) {
				// no suite context yet (data sources and providers initialise before the run): globals only
				vars = new HashMap<String, String>();
				String ref = "${" + name + "}";
				try {
					String v = context.getWorkflowContextHandler().templatize(ref);
					if(v!=null && !v.equals(ref)) vars.put(name, v);
				} catch (Exception e2) {
					// unresolved: the marker stays text
				}
				if(testCase!=null && testCase.getCarriedOverVariables()!=null && testCase.getCarriedOverVariables().containsKey(name)) {
					vars.put(name, testCase.getCarriedOverVariables().get(name));
				}
			}
			if(!vars.containsKey(name)) return Optional.empty();
			return Optional.<Object>of(vars.get(name)==null ? DbValues.NULL : vars.get(name));
		};
	}
}
