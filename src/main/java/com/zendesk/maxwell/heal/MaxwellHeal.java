package com.zendesk.maxwell.heal;

import com.zendesk.maxwell.MaxwellMysqlConfig;
import com.zendesk.maxwell.util.C3P0ConnectionPool;
import com.zendesk.maxwell.util.Logging;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;

/**
 * maxwell-heal: command line utility implementing the manual recovery steps of
 * the "Maxwell Purged GTID Crashloop" runbook.
 *
 * Usage: maxwell-heal gtid-purge|bump [--apply] [--uuid UUID] [--inc N]
 *
 * Default is a dry-run: it reports the position, the GTIDs that would be
 * skipped, and the resulting gtid_set, without touching the database.
 * --apply performs the write.
 *
 * Run it against a maxwell that is scaled down (or about to be restarted), so
 * no concurrent position writes race with the update.
 */
public class MaxwellHeal {
	static final Logger LOGGER = LoggerFactory.getLogger(MaxwellHeal.class);

	private void run(String[] argv) {
		MaxwellHealConfig config = new MaxwellHealConfig(argv);

		if ( config.log_level != null ) {
			Logging.setLevel(config.log_level);
		}

		C3P0ConnectionPool schemaPool = getSchemaConnectionPool(config);
		C3P0ConnectionPool replicationPool = getReplicationConnectionPool(config);
		try (final Connection schemaConnection = schemaPool.getConnection();
			final Connection replicationConnection = replicationPool.getConnection()) {

			HealService service = new HealService(schemaConnection, replicationConnection, config.databaseName);
			HealResult result;

			switch (config.operation) {
				case "gtid-purge":
					result = service.gtidPurge(config.apply);
					break;
				case "bump":
					result = service.bump(config.bumpUuid, config.bumpInc, config.apply);
					break;
				default:
					usage("unknown operation: " + config.operation);
					return;
			}

			printResult(result);
		} catch (Exception e) {
			LOGGER.error("maxwell-heal failed: " + e.getMessage(), e);
			System.exit(1);
		}
	}

	private void printResult(HealResult result) {
		System.out.println("operation:       " + result.operation);
		System.out.println("applied:         " + result.applied);
		System.out.println("skipped:         " + (result.skipped.isEmpty() ? "(none)" : result.skipped));
		System.out.println("gtid_set before: " + result.previousGtidSet);
		System.out.println("gtid_set after:  " + result.newGtidSet);
		System.out.println("note:            " + result.message);
	}

	private void usage(String message) {
		System.err.println(message);
		System.err.println("usage: maxwell-heal <gtid-purge|bump> [--apply] [--uuid <uuid>] [--inc <n>]");
		System.exit(1);
	}

	private C3P0ConnectionPool getSchemaConnectionPool(MaxwellHealConfig config) {
		MaxwellMysqlConfig mysql = config.mysql;
		mysql.database = config.databaseName;
		return getConnectionPool(mysql, "schema");
	}

	private C3P0ConnectionPool getReplicationConnectionPool(MaxwellHealConfig config) {
		return getConnectionPool(config.replicationMysql, "replication");
	}

	private C3P0ConnectionPool getConnectionPool(MaxwellMysqlConfig mysql, String name) {
		try {
			return new C3P0ConnectionPool(mysql.getConnectionURI(true), mysql.user, mysql.password);
		} catch (java.net.URISyntaxException e) {
			throw new RuntimeException("unable to build " + name + " jdbc connection URI", e);
		}
	}

	public static void main(String[] args) {
		MaxwellHeal heal = new MaxwellHeal();
		heal.run(args);
	}
}
