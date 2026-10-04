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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.gatf.db.DbConfig;
import com.gatf.db.DbException;
import com.gatf.db.DbMask;
import com.gatf.db.DbProvider;
import com.gatf.db.DbProviders;
import com.gatf.db.DbQuery;
import com.gatf.db.StoreArgs;
import com.gatf.executor.core.AcceptanceTestContext;

/**
 * Δ200: a data source for any {@link DbProvider} kind (Elasticsearch, OpenSearch, ClickHouse HTTP, DynamoDB,
 * Neo4j, ...), configured with {@code dataSourceClass: com.gatf.executor.dataprovider.StoreTestDataSource} and
 * {@code args: [kind, url, user, password, key=value...]} (see {@link StoreArgs}).
 *
 * <ul>
 * <li>Providers ({@code providerTestDataList}): {@code queryStr} is the store's query; {@code args[0]} of the
 *     provider, when set, is the target (index, table); {@code providerProperties} are the variable names and
 *     {@code sourceProperties} the matching column paths ({@code address.city}); without {@code sourceProperties}
 *     each variable reads the column of the same name. Provider queries are read-only. {@code :name} values bind
 *     workflow variables.</li>
 * <li>Hooks ({@code dataSourceHooks}, the seleasy {@code dsq} step) run {@link DbProvider#execute}, which needs the
 *     option {@code allowWrites=true}.</li>
 * <li>Δ185 assertions and Δ201 fixtures reach the provider through {@link #getDbProvider()}.</li>
 * </ul>
 */
public class StoreTestDataSource extends TestDataSource {

	private Logger logger = LogManager.getLogger(StoreTestDataSource.class.getSimpleName());

	private volatile DbProvider provider;

	public void init() {
		String kind = StoreArgs.kind(args);
		ClassLoader cl = getContext()!=null ? getProjectClassLoader() : null;
		DbConfig cfg = StoreArgs.config(getDataSourceName(), args, poolSize, newResourceCheckoutTimeMs, cl);
		logger.info("StoreTestDataSource configuration [" + StoreArgs.describe(kind, cfg) + "]");
		DbProvider p = DbProviders.create(kind, cl);
		try {
			p.open(cfg);
		} catch (RuntimeException | Error e) {
			p.close();
			throw e;
		}
		provider = p;
	}

	public void destroy() {
		DbProvider p = provider;
		provider = null;
		if(p!=null) {
			p.close();
		}
		logger.info("Releasing connections....");
	}

	@Override
	public DbProvider getDbProvider() {
		return provider;
	}

	private DbProvider open() {
		DbProvider p = provider;
		if(p==null) {
			throw new AssertionError("Data source " + getDataSourceName() + " is not initialised (init failed or it was destroyed)");
		}
		return p;
	}

	@Override
	public List<Map<String, String>> provide(GatfTestDataProvider provider, AcceptanceTestContext context) {
		return provide(provider, context, SQLDatabaseTestDataSource.workflowBinds(context, null));
	}

	/** A config provider with {@code :name} binds from {@code binds}. */
	public List<Map<String, String>> provide(GatfTestDataProvider provider, AcceptanceTestContext context, Function<String, Optional<Object>> binds) {
		if(provider==null || provider.getQueryStr()==null || provider.getQueryStr().trim().isEmpty()) {
			throw new DbException("Provider for data source " + getDataSourceName() + ": queryStr cannot be empty");
		}
		List<String> vars = names(provider.getProviderProperties());
		if(vars.isEmpty()) {
			throw new DbException("Provider for data source " + getDataSourceName() + ": need at least one variable name (providerProperties)");
		}
		List<String> props = names(provider.getSourceProperties());
		if(props.isEmpty()) {
			props = vars;
		} else if(props.size()!=vars.size()) {
			throw new DbException("property name and variable name sizes don't match");
		}
		String target = provider.getArgs()!=null && provider.getArgs().length>0 && provider.getArgs()[0]!=null
				? provider.getArgs()[0].trim() : null;
		DbQuery.Builder q = DbQuery.of(provider.getQueryStr().trim()).readOnly(true).strict(false);
		if(target!=null && !target.isEmpty()) q.target(target);
		if(binds!=null) q.named(binds);
		logger.info("Provider query on " + getDataSourceName() + (target!=null ? " (" + target + ")" : "") + ": "
				+ DbMask.mask(provider.getQueryStr().trim()));
		return open().query(q.build()).toVarsByName(props, vars);
	}

	@Override
	public boolean execute(String queryStr) {
		return execute(queryStr, SQLDatabaseTestDataSource.workflowBinds(getContext(), null));
	}

	/** Runs one write (a hook statement); true when it ran, any error throws. */
	public boolean execute(String queryStr, Function<String, Optional<Object>> binds) {
		if(queryStr==null || queryStr.trim().isEmpty()) {
			throw new DbException("Hook statement for data source " + getDataSourceName() + " cannot be empty");
		}
		DbQuery.Builder q = DbQuery.of(queryStr.trim()).strict(false);
		if(binds!=null) q.named(binds);
		open().execute(q.build());
		return true;
	}

	private static List<String> names(String csv) {
		List<String> out = new ArrayList<String>();
		if(csv==null) return out;
		for (String s : csv.split(",")) {
			if(!s.trim().isEmpty()) out.add(s.trim());
		}
		return out;
	}
}
