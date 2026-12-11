package com.zendesk.maxwell.heal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Implements the manual recovery procedures documented in the "Maxwell Purged
 * GTID Crashloop" runbook:
 *
 * - gtid-purge: the replication server has purged binlog GTIDs that the
 *   stored position still references ("Cannot replicate because the master
 *   purged required binary logs"). The stored gtid_set is moved up to
 *   {@code @@global.gtid_purged}, skipping every transaction in between.
 * - bump: a single transaction cannot be delivered to the producer (e.g.
 *   Pub/Sub "Request payload size exceeds the limit"); the end of that
 *   server's GTID interval is incremented to skip it.
 *
 * Both operations wipe maxwell's cached schema metadata tables so the schema
 * is recaptured on the next startup, exactly as the runbook prescribes.
 *
 * Callers are responsible for stopping maxwell (or shutting it down right
 * after an HTTP-triggered apply) so no concurrent position writes race with
 * the update.
 */
public class HealService {
	private static final Logger LOGGER = LoggerFactory.getLogger(HealService.class);

	private final Connection schemaConnection;
	private final Connection replicationConnection;
	private final String schemaDatabaseName;

	public HealService(Connection schemaConnection, Connection replicationConnection, String schemaDatabaseName) {
		this.schemaConnection = schemaConnection;
		this.replicationConnection = replicationConnection;
		this.schemaDatabaseName = schemaDatabaseName;
	}

	/**
	 * Move the stored position up to the replication server's
	 * {@code @@global.gtid_purged}, skipping everything the server has purged.
	 */
	public HealResult gtidPurge(boolean apply) throws SQLException {
		String stored = readStoredGtidSet();
		String purged = queryGtidPurged();

		String skipped;
		try (PreparedStatement s = replicationConnection.prepareStatement("SELECT GTID_SUBTRACT(?, ?)")) {
			s.setString(1, purged);
			s.setString(2, stored);
			try (ResultSet rs = s.executeQuery()) {
				rs.next();
				skipped = rs.getString(1);
			}
		}

		if (skipped == null || skipped.isEmpty()) {
			return new HealResult("gtid-purge", false, stored, stored, "",
				"nothing to skip: stored gtid_set is at or beyond @@global.gtid_purged");
		}

		HealResult result;
		if (apply) {
			applyHeal(purged);
			result = new HealResult("gtid-purge", true, stored, purged, skipped,
				"positions moved to @@global.gtid_purged; schema metadata wiped");
		} else {
			result = new HealResult("gtid-purge", false, stored, purged, skipped,
				"dry-run only; rerun with --apply (CLI) or apply=true (HTTP) to write");
		}

		logResult(result);
		return result;
	}

	/**
	 * Bump the end of {@code uuid}'s last GTID interval by {@code inc},
	 * preserving every other server's intervals. A null {@code uuid} requires
	 * the set to contain exactly one server.
	 */
	public HealResult bump(String uuid, long inc, boolean apply) throws SQLException {
		String stored = readStoredGtidSet();
		GtidSet set = GtidSet.parse(stored);

		String target = uuid;
		if (target == null || target.isEmpty()) {
			if (set.serverUuids().size() != 1) {
				throw new IllegalArgumentException(
					"gtid_set contains multiple servers (" + set.serverUuids() + "); specify which one to bump with --uuid");
			}
			target = set.serverUuids().get(0);
		}

		String skipped = set.skippedRange(target, inc);
		String bumped = set.bump(target, inc).toString();

		HealResult result;
		if (apply) {
			applyHeal(bumped);
			result = new HealResult("bump", true, stored, bumped, skipped,
				"interval for " + target + " bumped by " + inc + "; schema metadata wiped");
		} else {
			result = new HealResult("bump", false, stored, bumped, skipped,
				"dry-run only; rerun with --apply (CLI) or apply=true (HTTP) to write");
		}

		logResult(result);
		return result;
	}

	private void logResult(HealResult result) {
		LOGGER.info("MAXWELL-HEAL op={} applied={} skipped=\"{}\" gtid_set: \"{}\" -> \"{}\" ({})",
			result.operation, result.applied, result.skipped, result.previousGtidSet, result.newGtidSet, result.message);
	}

	/**
	 * Read the stored position. The runbook assumes a single row; refuse to
	 * operate when that assumption does not hold.
	 */
	private String readStoredGtidSet() throws SQLException {
		String gtidSet = null;
		int rows = 0;
		try (Statement s = schemaConnection.createStatement();
			ResultSet rs = s.executeQuery("SELECT server_id, client_id, gtid_set FROM `positions`")) {
			while (rs.next()) {
				rows++;
				gtidSet = rs.getString("gtid_set");
				LOGGER.info("MAXWELL-HEAL positions row: server_id={} client_id={} gtid_set=\"{}\"",
					rs.getLong("server_id"), rs.getString("client_id"), gtidSet);
			}
		}

		if (rows == 0)
			throw new IllegalStateException("no rows found in " + schemaDatabaseName + ".positions");
		if (rows > 1)
			throw new IllegalStateException(rows + " rows found in " + schemaDatabaseName
				+ ".positions; the runbook assumes exactly one - resolve manually before healing");

		return gtidSet == null ? "" : gtidSet.trim();
	}

	private String queryGtidPurged() throws SQLException {
		try (Statement s = replicationConnection.createStatement();
			ResultSet rs = s.executeQuery("SELECT @@global.gtid_purged")) {
			rs.next();
			String purged = rs.getString(1);
			return purged == null ? "" : purged.trim();
		}
	}

	/**
	 * Wipe the schema metadata tables and write the new gtid_set, in one
	 * transaction, mirroring the runbook's recovery SQL.
	 */
	private void applyHeal(String newGtidSet) throws SQLException {
		boolean oldAutoCommit = schemaConnection.getAutoCommit();
		schemaConnection.setAutoCommit(false);
		try {
			String[] tables = {"bootstrap", "columns", "databases", "heartbeats", "schemas", "tables"};
			for (String table : tables) {
				try (Statement s = schemaConnection.createStatement()) {
					int n = s.executeUpdate("DELETE FROM `" + table + "` WHERE true");
					LOGGER.info("MAXWELL-HEAL wiped {}.{}: {} rows", schemaDatabaseName, table, n);
				}
			}
			try (PreparedStatement s = schemaConnection.prepareStatement("UPDATE `positions` SET gtid_set = ?")) {
				s.setString(1, newGtidSet);
				int n = s.executeUpdate();
				LOGGER.info("MAXWELL-HEAL updated {} rows in {}.positions to gtid_set=\"{}\"", n, schemaDatabaseName, newGtidSet);
			}
			schemaConnection.commit();
		} catch (SQLException e) {
			schemaConnection.rollback();
			throw e;
		} finally {
			schemaConnection.setAutoCommit(oldAutoCommit);
		}
	}
}
