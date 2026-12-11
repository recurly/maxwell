package com.zendesk.maxwell.heal;

import joptsimple.OptionParser;
import joptsimple.OptionSet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Properties;

import com.zendesk.maxwell.MaxwellMysqlConfig;
import com.zendesk.maxwell.util.AbstractConfig;

/**
 * Configuration for the maxwell-heal CLI. Loads the same config.properties
 * (with its env_config_prefix, e.g. MAXWELL_*) that the maxwell process uses,
 * so heal runs with identical credentials and connection settings.
 */
public class MaxwellHealConfig extends AbstractConfig {
	static final Logger LOGGER = LoggerFactory.getLogger(MaxwellHealConfig.class);

	public MaxwellMysqlConfig mysql;
	public MaxwellMysqlConfig replicationMysql;
	public String  databaseName;
	public String  log_level;

	public String  operation;
	public String  bumpUuid;
	public Long    bumpInc;
	public boolean apply;

	public MaxwellHealConfig(String argv[]) {
		this.parse(argv);
		this.setDefaults();
	}

	protected OptionParser buildOptionParser() {
		OptionParser parser = new OptionParser();
		parser.accepts( "config", "location of config.properties file" ).withRequiredArg();
		parser.accepts( "env_config", "json object encoded config in an environment variable" ).withRequiredArg();
		parser.accepts( "env_config_prefix", "prefix of maxwell configuration environment variables" ).withRequiredArg();
		parser.accepts( "__separator_1", "" );
		parser.accepts( "log_level", "log level, one of DEBUG|INFO|WARN|ERROR. default: INFO" ).withRequiredArg();
		parser.accepts( "__separator_2", "" );
		parser.accepts( "host", "mysql host containing the maxwell schema database. default: localhost").withRequiredArg();
		parser.accepts( "user", "mysql username. default: maxwell" ).withRequiredArg();
		parser.accepts( "password", "mysql password" ).withOptionalArg();
		parser.accepts( "port", "mysql port. default: 3306" ).withRequiredArg();
		parser.accepts( "schema_database", "database that contains maxwell schema and state").withRequiredArg();
		parser.accepts( "__separator_3", "" );
		parser.accepts( "replication_host", "mysql server maxwell replicates from. default: (host)").withRequiredArg();
		parser.accepts( "replication_user", "username for replication_host" ).withRequiredArg();
		parser.accepts( "replication_password", "password for replication_host" ).withOptionalArg();
		parser.accepts( "replication_port", "port for replication_host" ).withRequiredArg();
		parser.accepts( "replication_jdbc_options", "jdbc options for replication_host, e.g. cloudsql socket factory" ).withRequiredArg();
		parser.accepts( "__separator_4", "" );
		parser.accepts( "apply", "actually write the fix. default: dry-run only").withOptionalArg();
		parser.accepts( "uuid", "server uuid whose GTID interval to bump (bump operation)" ).withRequiredArg();
		parser.accepts( "inc", "amount to bump the interval end by (bump operation). default: 1" ).withRequiredArg();
		parser.accepts( "help", "display help").forHelp();
		return parser;
	}

	private void parse(String [] argv) {
		OptionParser parser = buildOptionParser();
		OptionSet options = parser.parse(argv);

		final Properties properties;

		if (options.has("config")) {
			properties = readPropertiesFile((String) options.valueOf("config"), true);
		} else {
			properties = readPropertiesFile(DEFAULT_CONFIG_FILE, false);
		}

		if (options.has("env_config")) {
			Properties envConfigProperties = readPropertiesEnv((String) options.valueOf("env_config"));
			for (java.util.Map.Entry<Object, Object> entry : envConfigProperties.entrySet()) {
				properties.put(entry.getKey(), entry.getValue());
			}
		}

		// same envConfigPrefix handling as MaxwellConfig: e.g. MAXWELL_HOST -> host
		String envConfigPrefix = fetchStringOption("env_config_prefix", options, properties, null);
		if (envConfigPrefix != null) {
			String prefix = envConfigPrefix.toLowerCase();
			System.getenv().entrySet().stream()
				.filter(entry -> entry.getKey().toLowerCase().startsWith(prefix))
				.forEach(entry -> {
					String newKey = entry.getKey().toLowerCase().replaceFirst(prefix, "");
					if (properties.put(newKey, entry.getValue()) != null) {
						LOGGER.debug("Got env variable {} and replacing config key {}", entry.getKey(), newKey);
					} else {
						LOGGER.debug("Got env variable {} as config key {}", entry.getKey(), newKey);
					}
				});
		}

		if (options.has("help")) {
			usage("Help for Maxwell Heal:\n\nmaxwell-heal <gtid-purge|bump> [--apply] [--uuid <uuid>] [--inc <n>]", parser);
		}

		if (options.has("log_level"))
			this.log_level = parseLogLevel((String) options.valueOf("log_level"));

		java.util.List<?> arguments = options.nonOptionArguments();
		if (arguments.isEmpty())
			usage("please specify an operation: gtid-purge or bump", parser);
		if (arguments.size() > 1)
			usage("unknown argument(s): " + arguments, parser);

		this.operation = (String) arguments.get(0);
		if (!operation.equals("gtid-purge") && !operation.equals("bump"))
			usage("unknown operation '" + operation + "'; expected gtid-purge or bump", parser);

		this.apply = options.has("apply");
		this.bumpUuid = fetchStringOption("uuid", options, properties, null);
		this.bumpInc = fetchLongOption("inc", options, properties, 1L);

		this.mysql = parseMysqlConfig("", options, properties);
		if ( this.mysql.host == null )
			this.mysql.host = "localhost";

		this.replicationMysql = parseMysqlConfig("replication_", options, properties);
		if ( replicationMysql.host == null && replicationMysql.port.equals(mysql.port) ) {
			this.replicationMysql = this.mysql;
		} else {
			if ( replicationMysql.user == null )
				replicationMysql.user = mysql.user;

			if ( replicationMysql.password == null )
				replicationMysql.password = mysql.password;
		}

		this.databaseName = fetchStringOption("schema_database", options, properties, "maxwell");
	}

	private void usage(String string, OptionParser parser) {
		System.out.println(string);
		System.out.println();
		try {
			parser.printHelpOn(System.out);
			System.exit(1);
		} catch (java.io.IOException e) { }
	}

	private String parseLogLevel(String level) {
		level = level.toLowerCase();
		if ( !( level.equals("debug") || level.equals("info") || level.equals("warn") || level.equals("error")))
			usage("unknown log level: " + level);
		return level;
	}

	private void setDefaults() {
		if ( this.log_level == null ) {
			this.log_level = "INFO";
		}
	}
}
