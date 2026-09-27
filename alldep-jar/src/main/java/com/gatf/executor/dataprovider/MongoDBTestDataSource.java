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

import com.gatf.GatfAssert;
import com.gatf.db.DbConfig;
import com.gatf.db.DbMask;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.MongoDbProvider;
import com.gatf.executor.core.AcceptanceTestContext;
import com.mongodb.client.MongoClient;

/**
 * @author Sumeet Chhetri
 * The mongodb test case data provider implementation
 *
 * Δ184: a thin adapter over {@link MongoDbProvider} (the DbProvider SPI). The config (host[,host], port[,port],
 * database[, user[, password]]) is unchanged. What changed: one MongoClient per data source (the driver pools,
 * sized by poolSize), host:port joined correctly, credentials URL-encoded and masked, an invalid query JSON or an
 * empty collection name fails, nested values map to JSON, and {@code ":name"} values bind workflow variables.
 */
public class MongoDBTestDataSource extends TestDataSource {

	private Logger logger = LogManager.getLogger(MongoDBTestDataSource.class.getSimpleName());

	private volatile MongoDbProvider provider;

	private Function<String, MongoClient> clientFactory;

	/** Δ184: for tests, a client factory (a java.lang.reflect.Proxy client works); null uses MongoClients.create. */
	public void setClientFactory(Function<String, MongoClient> clientFactory) {
		this.clientFactory = clientFactory;
	}

	public void init() {
		if(args==null || args.length==0) {
			throw new AssertionError("No arguments passed to the MongoDBTestDataProvider");
		}

		if(args.length<3) {
			throw new AssertionError("The arguments, namely mongodb-host, mongodb-port, mongodb-database are " +
					" mandatory for MongoDBTestDataProvider");
		}

		GatfAssert.assertNotNull("mongodb-host cannot be empty", args[0]);
		GatfAssert.assertNotNull("mongodb-port cannot be empty", args[1]);
		GatfAssert.assertNotNull("mongodb-database cannot be empty", args[2]);

		String host = args[0].trim();
		String port = args[1].trim();
		String dbName = args[2].trim();

		GatfAssert.assertFalse("mongodb-host cannot be empty", host.isEmpty());
		GatfAssert.assertFalse("mongodb-port cannot be empty", port.isEmpty());
		GatfAssert.assertFalse("mongodb-database cannot be empty", dbName.isEmpty());

		String username = null, password = "";
		if(args.length>3) {
			GatfAssert.assertNotNull("mongodb-user cannot be empty", args[3]);
			GatfAssert.assertFalse("mongodb-user cannot be empty", args[3].isEmpty());

			username = com.gatf.secret.Secrets.expand(args[3].trim());   // Δ185: ${secret:...} refs resolve here (Δ174 masks them)
			if(args.length>4 && args[4]!=null)
				password = com.gatf.secret.Secrets.expand(args[4].trim());
		}
		DbMask.register(password);

		StringBuilder build = new StringBuilder();
		build.append("MongoDBTestDataSource configuration [\n");
		build.append(String.format("mongodb-host is %s\n", host));
		build.append(String.format("mongodb-port is %s\n", port));
		build.append(String.format("mongodb-database is %s\n", dbName));
		if(username!=null) {
			build.append(String.format("mongodb-user is %s\n", username));
			build.append(String.format("mongodb-password is %s\n", password.isEmpty() ? "" : DbMask.MASK));
		}
		logger.info(build.toString());

		DbConfig cfg = DbConfig.builder(getDataSourceName())
				.url(MongoDbProvider.connectionString(host, port, username, password, poolSize))
				.user(username).password(password).poolSize(poolSize).option("database", dbName)
				.build();
		MongoDbProvider p = clientFactory==null ? new MongoDbProvider() : new MongoDbProvider(clientFactory);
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

	public List<Map<String, String>> provide(String queryStr, String collectionName, String propertyNames, String vars, AcceptanceTestContext context) {
		return provide(queryStr, collectionName, propertyNames, vars, context, null);
	}

	/** Δ184: as above, binding {@code ":name"} values from {@code binds}. */
	public List<Map<String, String>> provide(String queryStr, String collectionName, String propertyNames, String vars, AcceptanceTestContext context, Function<String, Optional<Object>> binds) {
		GatfTestDataProvider provider = new GatfTestDataProvider();
		provider.setQueryStr(queryStr);
		provider.setArgs(new String[] {collectionName});
		provider.setSourceProperties(propertyNames);
		provider.setProviderProperties(vars);
		return provide(provider, context, binds);
	}

	public List<Map<String, String>> provide(GatfTestDataProvider provider, AcceptanceTestContext context) {
		return provide(provider, context, SQLDatabaseTestDataSource.workflowBinds(context, null));
	}

	/** Δ184: a config provider with {@code ":name"} binds from {@code binds} (live providers pass the test case's variables). */
	public List<Map<String, String>> provide(GatfTestDataProvider provider, AcceptanceTestContext context, Function<String, Optional<Object>> binds) {
		GatfAssert.assertNotNull("provider cannot be null", provider);
		GatfAssert.assertTrue("provider cannot be null", provider.getArgs()!=null && provider.getArgs().length>0);
		GatfAssert.assertNotNull("mongodb-collection cannot be empty", provider.getArgs()[0]);
		GatfAssert.assertNotNull("queryString cannot be empty", provider.getQueryStr());
		GatfAssert.assertNotNull("variableNames cannot be empty", provider.getSourceProperties());
		GatfAssert.assertNotNull("propertyNames cannot be empty", provider.getProviderProperties());

		String collName = provider.getArgs()[0].trim();
		String queryString = provider.getQueryStr().trim();
		String variableNames = provider.getProviderProperties();
		String propertyNames = provider.getSourceProperties();

		// Δ184: was assertNotNull(msg, collName.isEmpty()), which never failed
		GatfAssert.assertFalse("mongodb-collection cannot be empty", collName.isEmpty());
		GatfAssert.assertFalse("queryString cannot be empty", queryString.isEmpty());

		List<String> variableNamesArr = new ArrayList<String>();
		for (String varName : variableNames.split(",")) {
			if(!varName.trim().isEmpty()) {
				variableNamesArr.add(varName);
			}
		}
		GatfAssert.assertTrue("need to define at-least a single variable name",
				!variableNames.isEmpty() && variableNames.split(",").length>0 && variableNamesArr.size()>0);

		List<String> propertyNamesArr = new ArrayList<String>();
		for (String varName : propertyNames.split(",")) {
			if(!varName.trim().isEmpty()) {
				propertyNamesArr.add(varName);
			}
		}
		GatfAssert.assertTrue("need to define at-least a single property name",
				!propertyNames.isEmpty() && propertyNames.split(",").length>0 && propertyNamesArr.size()>0);

		GatfAssert.assertTrue("property name and variable name sizes don't match",
				propertyNamesArr.size()==variableNamesArr.size());

		StringBuilder build = new StringBuilder();
		build.append("Provider configuration [\n");
		build.append(String.format("dataSource name is %s\n", getDataSourceName()));
		build.append(String.format("mongodb-collection is %s\n", collName));
		build.append(String.format("queryString is %s\n", DbMask.mask(queryString)));
		build.append(String.format("propertyNames is %s\n", propertyNames));
		build.append(String.format("variableNames is %s]", variableNames));
		logger.info(build.toString());

		DbQuery q = DbQuery.of(queryString).target(collName).named(binds).strict(false).build();
		return open().query(q).toVarsByName(propertyNamesArr, variableNamesArr);
	}

	/**
	 * Runs a {@code db.<coll>.insert|remove|save(...)} hook statement. Δ184: true when it ran without error (it used
	 * to be false when nothing matched), and any error throws.
	 */
	public boolean execute(String queryStr) {
		// hooks: ":name" values bind global/suite workflow variables
		return execute(queryStr, SQLDatabaseTestDataSource.workflowBinds(getContext(), null));
	}

	/** Δ184: as {@link #execute(String)}, binding {@code ":name"} values from {@code binds}. */
	public boolean execute(String queryStr, Function<String, Optional<Object>> binds) {
		GatfAssert.assertNotNull("queryString cannot be empty", queryStr);
		GatfAssert.assertFalse("queryString cannot be empty", queryStr.trim().isEmpty());

		StringBuilder build = new StringBuilder();
		build.append("DataSourceHook configuration [\n");
		build.append(String.format("dataSource name is %s\n", getDataSourceName()));
		build.append(String.format("queryString is %s]", DbMask.mask(queryStr.trim())));
		logger.info(build.toString());

		open().execute(DbQuery.of(queryStr.trim()).named(binds).strict(false).build());
		return true;
	}

	private MongoDbProvider open() {
		MongoDbProvider p = provider;
		if(p==null) {
			throw new AssertionError("Data source " + getDataSourceName() + " is not initialised (init failed or it was destroyed)");
		}
		return p;
	}
}
