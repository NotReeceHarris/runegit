package com.runegit.ge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class GeTaxTest
{
	@Test
	public void twoPercentRoundedDownPerItem()
	{
		assertEquals(22, GeTax.perItem("Abyssal whip", 1100, 2));
		// 2% of 1,149 is 22.98 -> 22
		assertEquals(22, GeTax.perItem("Abyssal whip", 1149, 2));
		assertEquals(220, GeTax.total("Abyssal whip", 1100, 10, 2));
	}

	@Test
	public void noTaxUnderFiftyGp()
	{
		assertEquals(0, GeTax.perItem("Some cheap thing", 49, 2));
		assertEquals(1, GeTax.perItem("Some cheap thing", 50, 2));
	}

	@Test
	public void cappedAtFiveMillionPerItem()
	{
		assertEquals(5_000_000, GeTax.perItem("Twisted bow", 2_000_000_000L, 2));
		assertEquals(10_000_000, GeTax.total("Twisted bow", 2_000_000_000L, 2, 2));
	}

	@Test
	public void exemptItemsAreNotTaxedRegardlessOfCase()
	{
		assertTrue(GeTax.isExempt("Old school bond"));
		assertTrue(GeTax.isExempt("  HAMMER "));
		assertTrue(GeTax.isExempt("Lobster"));
		assertEquals(0, GeTax.perItem("Old school bond", 8_000_000, 2));
		assertFalse(GeTax.isExempt("Shark"));
		assertFalse(GeTax.isExempt(null));
	}

	@Test
	public void zeroRateMeansNoTax()
	{
		assertEquals(0, GeTax.perItem("Abyssal whip", 1_000_000, 0));
	}
}
