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

import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.gatf.db.DbConfig;
import com.gatf.db.DbMask;
import com.gatf.db.DbProvider;
import com.gatf.db.DbProviders;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.executor.core.AcceptanceTestContext;

/**
 * Δ199: a data source over any {@link DbProvider} kind, configured with {@code key=value} args (secret refs such as
 * {@code password=${secret:env:CASS_PASSWORD}} resolve here). Subclasses name the kind and the keys they accept
 * ({@link CassandraTestDataSource}, {@link RedisTestDataSource}); an unknown key fails, so a typo can't be ignored.
 *
 * <p>Providers ({@code providerTestDataList} entries, the seleasy {@code #sql} loop) run a read and map rows to
 * variables: by name when {@code sourceProperties} lists the columns, or when every variable is a column name;
 * otherwise by position. Hooks and the seleasy {@code dsq} step run {@link DbProvider#execute}.
 */
public abstract class ProviderTestDataSource extends TestDataSource {

	private final Logger logger = LogManager.getLogger(getClass().getSimpleName());

	/** Keys every kind accepts. */
	protected static final Set<String> COMMON_KEYS = Set.of("user", "password", "queryTimeoutSec", "tls", "truststore",
			"truststorePassword", "truststoreType", "keystore", "keystorePassword", "keystoreType", "hostnameValidation", "driverPath");

	private volatile DbProvider provider;

	private Function<DbConfig, DbProvider> providerFactory;

	private URLClassLoader driverLoader;

	/** The provider kind ({@code cassandra}, {@code redis}). */
	protected abstract String kind();

	/** The arg that holds the address list ({@code contactPoints}, {@code nodes}). */
	protected abstract String addressKey();

	/** Store-specific keys, on top of {@link #COMMON_KEYS} and {@link #addressKey()}. */
	protected abstract Set<String> optionKeys();

	/** For tests: a provider factory (a provider over a fake client); null looks the kind up in {@link DbProviders}. */
	public void setProviderFactory(Function<DbConfig, DbProvider> providerFactory) {
		this.providerFactory = providerFactory;
	}

	/** {@code key=value} args as a map; values have their {@code ${secret:...}} refs resolved. */
	public Map<String, String> parseArgs(String[] args) {
		if (args == null || args.length == 0) {
			throw new AssertionError("No arguments passed to the " + getClass().getSimpleName() + " (" + addressKey() + "=... is required)");
		}
		Set<String> known = new TreeSet<String>(COMMON_KEYS);
		known.addAll(optionKeys());
		known.add(addressKey());
		Map<String, String> out = new LinkedHashMap<String, String>();
		for (int i = 0; i < args.length; i++) {
			String a = args[i] == null ? "" : args[i].trim();
			int eq = a.indexOf('=');
			if (eq <= 0) {
				throw new AssertionError("Argument " + (i + 1) + " of data source " + getDataSourceName() + " is not key=value; known keys: " + known);
			}
			String k = a.substring(0, eq).trim();
			if (!known.contains(k)) {
				throw new AssertionError("Unknown argument '" + k + "' for data source " + getDataSourceName() + "; known keys: " + known);
			}
			if (out.containsKey(k)) {
				throw new AssertionError("Argument '" + k + "' is given twice for data source " + getDataSourceName());
			}
			out.put(k, com.gatf.secret.Secrets.expand(a.substring(eq + 1).trim()));
		}
		if (!out.containsKey(addressKey()) || out.get(addressKey()).isEmpty()) {
			throw new AssertionError(addressKey() + "=... is required for data source " + getDataSourceName());
		}
		return out;
	}

	/**
	 * The class loader for the driver: the project's (the Maven plugin puts the project's test dependencies there), plus
	 * the jars of {@code driverPath} (a jar or a folder of jars, relative to the test-case base) when it is set, for runs
	 * from the {@code gatf} launcher, whose class path can't be extended.
	 */
	protected ClassLoader driverClassLoader(String driverPath) {
		ClassLoader parent = getContext() != null ? getProjectClassLoader() : null;
		if (driverPath == null || driverPath.isEmpty()) return parent;
		File f = getContext() != null ? getResourceFile(driverPath) : new File(driverPath);
		File[] jars = f.isDirectory() ? f.listFiles((d, n) -> n.endsWith(".jar")) : f.isFile() ? new File[] {f} : null;
		if (jars == null || jars.length == 0) {
			throw new AssertionError("driverPath of data source " + getDataSourceName() + " has no jar: " + f.getPath());
		}
		Arrays.sort(jars);
		List<URL> urls = new ArrayList<URL>();
		for (File j : jars) {
			try {
				urls.add(j.toURI().toURL());
			} catch (MalformedURLException e) {
				throw new AssertionError("Bad driver jar " + j.getPath());
			}
		}
		driverLoader = new URLClassLoader("gatf-" + kind() + "-driver", urls.toArray(new URL[0]),
				parent != null ? parent : ProviderTestDataSource.class.getClassLoader());
		return driverLoader;
	}

	/** The provider config from the args: address as the url, credentials, options. */
	public DbConfig config(Map<String, String> a) {
		DbConfig.Builder b = DbConfig.builder(getDataSourceName()).url(a.get(addressKey()))
				.user(a.get("user")).password(a.get("password")).poolSize(poolSize).maxWaitMs(newResourceCheckoutTimeMs)
				.classLoader(driverClassLoader(a.get("driverPath")));
		if (a.containsKey("queryTimeoutSec")) {
			try {
				b.queryTimeoutSec(Integer.parseInt(a.get("queryTimeoutSec")));
			} catch (NumberFormatException e) {
				throw new AssertionError("queryTimeoutSec must be a number for data source " + getDataSourceName());
			}
		}
		for (Map.Entry<String, String> e : a.entrySet()) {
			if (!e.getKey().equals(addressKey()) && !e.getKey().equals("user") && !e.getKey().equals("password") && !e.getKey().equals("driverPath")) {
				b.option(e.getKey(), e.getValue());
			}
		}
		return b.build();
	}

	public void init() {
		DbConfig cfg = config(parseArgs(args));
		logger.info(getClass().getSimpleName() + " configuration [" + cfg + "]");
		try {
			DbProvider p = providerFactory != null ? providerFactory.apply(cfg) : DbProviders.create(kind(), cfg.classLoader());
			p.open(cfg);
			provider = p;
		} catch (RuntimeException | Error e) {
			destroy();   // closes the driverPath class loader
			throw e;
		}
	}

	public void destroy() {
		DbProvider p = provider;
		provider = null;
		if (p != null) {
			p.close();
			logger.info("Releasing connections....");
		}
		URLClassLoader l = driverLoader;
		driverLoader = null;
		if (l != null) {
			try {
				l.close();
			} catch (IOException e) {
				// best effort
			}
		}
	}

	@Override
	public DbProvider getDbProvider() {
		return provider;
	}

	public List<Map<String, String>> provide(GatfTestDataProvider provider, AcceptanceTestContext context) {
		return provide(provider, context, SQLDatabaseTestDataSource.workflowBinds(context, null));
	}

	/** A config provider: its query read with {@code :name} binds from {@code binds}, rows mapped to its variables. */
	public List<Map<String, String>> provide(GatfTestDataProvider provider, AcceptanceTestContext context, Function<String, Optional<Object>> binds) {
		if (provider == null || provider.getQueryStr() == null || provider.getQueryStr().trim().isEmpty()) {
			throw new AssertionError("queryString cannot be empty");
		}
		List<String> vars = names(provider.getProviderProperties(), "need to define at-least a single variable name");
		List<String> props = provider.getSourceProperties() == null || provider.getSourceProperties().trim().isEmpty()
				? null : names(provider.getSourceProperties(), "need to define at-least a single property name");
		if (props != null && props.size() != vars.size()) {
			throw new AssertionError("property name and variable name sizes don't match");
		}
		logger.info("Provider configuration [dataSource name is " + getDataSourceName() + ", queryString is "
				+ DbMask.mask(provider.getQueryStr().trim()) + ", variableNames is " + provider.getProviderProperties() + "]");
		DbQuery q = DbQuery.of(provider.getQueryStr().trim()).named(binds).strict(false).readOnly(true).build();
		return toVars(open().query(q), props, vars);
	}

	/** The seleasy {@code #sql} loop: {@code query} read into {@code vars} (comma-separated). */
	public List<Map<String, String>> provide(String queryStr, String vars, AcceptanceTestContext context, Function<String, Optional<Object>> binds) {
		GatfTestDataProvider p = new GatfTestDataProvider();
		p.setQueryStr(queryStr);
		p.setProviderProperties(vars);
		return provide(p, context, binds);
	}

	/** Rows to variables: by name ({@code props}, or the variables themselves when all are columns), else by position. */
	static List<Map<String, String>> toVars(DbResult r, List<String> props, List<String> vars) {
		if (r.size() == 0) return new ArrayList<Map<String, String>>();
		if (props != null) return r.toVarsByName(props, vars);
		boolean byName = true;
		for (String v : vars) {
			if (!v.equals("_") && !r.columns().contains(v)) { byName = false; break; }
		}
		return byName ? r.toVarsByName(vars, vars) : r.toVarsByPosition(vars);
	}

	private static List<String> names(String csv, String error) {
		List<String> out = new ArrayList<String>();
		if (csv != null) {
			for (String v : csv.split(",")) {
				if (!v.trim().isEmpty()) out.add(v.trim());
			}
		}
		if (out.isEmpty()) throw new AssertionError(error);
		return Collections.unmodifiableList(out);
	}

	public boolean execute(String queryStr) {
		return execute(queryStr, SQLDatabaseTestDataSource.workflowBinds(getContext(), null));
	}

	/** A hook / {@code dsq} statement with {@code :name} binds from {@code binds}; true when it ran, any error throws. */
	public boolean execute(String queryStr, Function<String, Optional<Object>> binds) {
		if (queryStr == null || queryStr.trim().isEmpty()) throw new AssertionError("queryString cannot be empty");
		logger.info("DataSourceHook configuration [dataSource name is " + getDataSourceName() + ", queryString is " + DbMask.mask(queryStr.trim()) + "]");
		open().execute(DbQuery.of(queryStr.trim()).named(binds).strict(false).build());
		return true;
	}

	private DbProvider open() {
		DbProvider p = provider;
		if (p == null) {
			throw new AssertionError("Data source " + getDataSourceName() + " is not initialised (init failed or it was destroyed)");
		}
		return p;
	}
}
