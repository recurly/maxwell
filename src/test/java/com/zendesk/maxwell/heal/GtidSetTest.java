package com.zendesk.maxwell.heal;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class GtidSetTest {

	@Test
	public void testRoundTripSimple() {
		String in = "68871aeb-3697-11f0-a30a-42010a9b0412:1-54321";
		assertEquals(in, GtidSet.parse(in).toString());
	}

	@Test
	public void testRoundTripMultipleServers() {
		String in = "11111111-1111-1111-1111-111111111111:1-54321,22222222-2222-2222-2222-222222222222:1-3:10-20";
		assertEquals(in, GtidSet.parse(in).toString());
	}

	@Test
	public void testWhitespaceAndNewlines() {
		String in = "11111111-1111-1111-1111-111111111111:1-5,\n 22222222-2222-2222-2222-222222222222:1-3";
		assertEquals("11111111-1111-1111-1111-111111111111:1-5,22222222-2222-2222-2222-222222222222:1-3", GtidSet.parse(in).toString());
	}

	@Test
	public void testSingleTransactionInterval() {
		String in = "11111111-1111-1111-1111-111111111111:42";
		assertEquals(in, GtidSet.parse(in).toString());
	}

	@Test
	public void testBumpLastIntervalByOne() {
		GtidSet set = GtidSet.parse("11111111-1111-1111-1111-111111111111:1-54321");
		assertEquals("11111111-1111-1111-1111-111111111111:1-54322", set.bump("11111111-1111-1111-1111-111111111111", 1).toString());
		assertEquals("11111111-1111-1111-1111-111111111111:54322", set.skippedRange("11111111-1111-1111-1111-111111111111", 1));
	}

	@Test
	public void testBumpByFive() {
		GtidSet set = GtidSet.parse("11111111-1111-1111-1111-111111111111:1-54321");
		assertEquals("11111111-1111-1111-1111-111111111111:1-54326", set.bump("11111111-1111-1111-1111-111111111111", 5).toString());
		assertEquals("11111111-1111-1111-1111-111111111111:54322-54326", set.skippedRange("11111111-1111-1111-1111-111111111111", 5));
	}

	@Test
	public void testBumpPreservesOtherServers() {
		GtidSet set = GtidSet.parse("11111111-1111-1111-1111-111111111111:1-54321,22222222-2222-2222-2222-222222222222:1-3:10-20");
		assertEquals("11111111-1111-1111-1111-111111111111:1-54321,22222222-2222-2222-2222-222222222222:1-3:10-21", set.bump("22222222-2222-2222-2222-222222222222", 1).toString());
		assertEquals("22222222-2222-2222-2222-222222222222:21", set.skippedRange("22222222-2222-2222-2222-222222222222", 1));
	}

	@Test
	public void testBumpSingleTransactionForm() {
		GtidSet set = GtidSet.parse("11111111-1111-1111-1111-111111111111:42");
		assertEquals("11111111-1111-1111-1111-111111111111:42-43", set.bump("11111111-1111-1111-1111-111111111111", 1).toString());
		assertEquals("11111111-1111-1111-1111-111111111111:43", set.skippedRange("11111111-1111-1111-1111-111111111111", 1));
	}

	@Test
	public void testBumpUnknownUuidFails() {
		GtidSet set = GtidSet.parse("11111111-1111-1111-1111-111111111111:1-5");
		try {
			set.bump("22222222-2222-2222-2222-222222222222", 1);
			fail("expected IllegalArgumentException");
		} catch (IllegalArgumentException e) {
			assertTrue(e.getMessage().contains("22222222-2222-2222-2222-222222222222"));
		}
	}

	@Test
	public void testBumpZeroIncrementFails() {
		GtidSet set = GtidSet.parse("11111111-1111-1111-1111-111111111111:1-5");
		try {
			set.skippedRange("11111111-1111-1111-1111-111111111111", 0);
			fail("expected IllegalArgumentException");
		} catch (IllegalArgumentException e) {
			assertTrue(e.getMessage().contains("increment"));
		}
	}

	@Test
	public void testMalformedUuidFails() {
		try {
			GtidSet.parse("not-a-uuid:1-5");
			fail("expected IllegalArgumentException");
		} catch (IllegalArgumentException e) {
			assertTrue(e.getMessage().contains("uuid"));
		}
	}

	@Test
	public void testMalformedIntervalFails() {
		try {
			GtidSet.parse("11111111-1111-1111-1111-111111111111:1-x");
			fail("expected IllegalArgumentException");
		} catch (IllegalArgumentException e) {
			assertTrue(e.getMessage().contains("interval"));
		}
	}

	@Test
	public void testEmptyAndNullSets() {
		assertTrue(GtidSet.parse("").isEmpty());
		assertTrue(GtidSet.parse(null).isEmpty());
	}

	@Test
	public void testServerUuids() {
		GtidSet set = GtidSet.parse("11111111-1111-1111-1111-111111111111:1-5,22222222-2222-2222-2222-222222222222:1-3");
		assertEquals(2, set.serverUuids().size());
		assertEquals("11111111-1111-1111-1111-111111111111", set.serverUuids().get(0));
		assertEquals("22222222-2222-2222-2222-222222222222", set.serverUuids().get(1));
	}
}
