package com.zendesk.maxwell.heal;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Minimal parser/formatter for MySQL GTID sets as stored in maxwell's
 * {@code positions.gtid_set} column, e.g. {@code uuid1:1-5,uuid2:7-9}.
 *
 * Handles the colon-separated interval form ({@code uuid:1-5:10-20}), single
 * transaction form ({@code uuid:5}), whitespace and newlines between groups.
 */
public class GtidSet {
	public static class Interval {
		public final long start;
		public long end;

		public Interval(long start, long end) {
			this.start = start;
			this.end = end;
		}
	}

	private final LinkedHashMap<String, List<Interval>> servers;

	private GtidSet(LinkedHashMap<String, List<Interval>> servers) {
		this.servers = servers;
	}

	public static GtidSet parse(String gtidSet) {
		LinkedHashMap<String, List<Interval>> servers = new LinkedHashMap<>();
		if (gtidSet == null) {
			return new GtidSet(servers);
		}

		String normalized = gtidSet.replaceAll("\\s+", "");
		if (normalized.isEmpty()) {
			return new GtidSet(servers);
		}

		for (String group : normalized.split(",")) {
			if (group.isEmpty())
				continue;

			String[] tokens = group.split(":");
			if (tokens.length < 2)
				throw new IllegalArgumentException("malformed GTID group '" + group + "' in set '" + gtidSet + "'");

			String uuid = tokens[0];
			if (!isUuid(uuid))
				throw new IllegalArgumentException("malformed server uuid '" + uuid + "' in set '" + gtidSet + "'");

			List<Interval> intervals = servers.computeIfAbsent(uuid, k -> new ArrayList<>());
			for (int i = 1; i < tokens.length; i++) {
				intervals.add(parseInterval(uuid, tokens[i]));
			}
		}
		return new GtidSet(servers);
	}

	private static Interval parseInterval(String uuid, String token) {
		String[] range = token.split("-");
		try {
			if (range.length == 1) {
				long v = Long.parseLong(range[0]);
				return new Interval(v, v);
			} else if (range.length == 2) {
				long start = Long.parseLong(range[0]);
				long end = Long.parseLong(range[1]);
				if (end < start)
					throw new IllegalArgumentException("inverted interval '" + token + "' for " + uuid);
				return new Interval(start, end);
			}
		} catch (NumberFormatException e) {
			throw new IllegalArgumentException("malformed interval '" + token + "' for " + uuid);
		}
		throw new IllegalArgumentException("malformed interval '" + token + "' for " + uuid);
	}

	private static boolean isUuid(String s) {
		return s.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
	}

	/** true if the set contains no server uuids */
	public boolean isEmpty() {
		return servers.isEmpty();
	}

	public List<String> serverUuids() {
		return new ArrayList<>(servers.keySet());
	}

	public List<Interval> intervalsFor(String uuid) {
		List<Interval> intervals = servers.get(uuid);
		return intervals == null ? null : new ArrayList<>(intervals);
	}

	/**
	 * Increment the end of the last interval of {@code uuid} by {@code inc},
	 * mirroring the manual fix of bumping e.g. {@code 1-54321} to {@code 1-54322}.
	 * All other servers and intervals are preserved unchanged.
	 */
	public GtidSet bump(String uuid, long inc) {
		List<Interval> intervals = servers.get(uuid);
		if (intervals == null)
			throw new IllegalArgumentException("gtid_set contains no server " + uuid + "; known servers: " + servers.keySet());

		LinkedHashMap<String, List<Interval>> copy = new LinkedHashMap<>();
		for (Map.Entry<String, List<Interval>> e : servers.entrySet()) {
			List<Interval> copied = new ArrayList<>();
			for (Interval i : e.getValue())
				copied.add(new Interval(i.start, i.end));
			copy.put(e.getKey(), copied);
		}

		Interval last = copy.get(uuid).get(copy.get(uuid).size() - 1);
		last.end = last.end + inc;
		return new GtidSet(copy);
	}

	/**
	 * The transaction range skipped by a bump of the last interval of
	 * {@code uuid} by {@code inc}, e.g. bumping 1-54321 by 1 skips "uuid:54322".
	 */
	public String skippedRange(String uuid, long inc) {
		List<Interval> intervals = servers.get(uuid);
		if (intervals == null)
			throw new IllegalArgumentException("gtid_set contains no server " + uuid + "; known servers: " + servers.keySet());

		Interval last = intervals.get(intervals.size() - 1);
		long from = last.end + 1;
		long to = last.end + inc;
		if (inc < 1)
			throw new IllegalArgumentException("increment must be >= 1");
		if (from == to)
			return uuid + ":" + from;
		return uuid + ":" + from + "-" + to;
	}

	@Override
	public String toString() {
		StringBuilder sb = new StringBuilder();
		for (Map.Entry<String, List<Interval>> e : servers.entrySet()) {
			if (sb.length() > 0)
				sb.append(",");
			sb.append(e.getKey());
			for (Interval i : e.getValue()) {
				sb.append(":");
				if (i.start == i.end) {
					sb.append(i.start);
				} else {
					sb.append(i.start).append("-").append(i.end);
				}
			}
		}
		return sb.toString();
	}
}
