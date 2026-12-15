package com.zendesk.maxwell.heal;

/**
 * Result of a heal operation, returned to both the CLI and the HTTP endpoint.
 */
public class HealResult {
	public String operation;
	public boolean applied;
	public String previousGtidSet;
	public String newGtidSet;
	/** the GTID set that was skipped over by this heal */
	public String skipped;
	public String message;

	public HealResult(String operation, boolean applied, String previousGtidSet, String newGtidSet, String skipped, String message) {
		this.operation = operation;
		this.applied = applied;
		this.previousGtidSet = previousGtidSet;
		this.newGtidSet = newGtidSet;
		this.skipped = skipped;
		this.message = message;
	}
}
