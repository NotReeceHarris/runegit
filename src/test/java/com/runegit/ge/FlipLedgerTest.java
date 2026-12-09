package com.runegit.ge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.runegit.data.Models.GeState;
import java.time.Instant;
import org.junit.Test;

public class FlipLedgerTest
{
	private static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");

	@Test
	public void fifoConsumesOldestLotFirst()
	{
		FlipLedger l = new FlipLedger(new GeState());
		l.buy(1, "Item", 10, 1000, "a", T0);                    // 100 each
		l.buy(1, "Item", 10, 2000, "b", T0.plusSeconds(60));    // 200 each

		FlipLedger.SellResult r = l.sell(1, "Item", 15, 4500, 0, "s", T0.plusSeconds(3600));
		assertNotNull(r.flip);
		assertNull(r.unmatched);
		assertEquals(15, r.flip.qty);
		// cost = 10*100 + 5*200 = 2000 ; revenue 4500
		assertEquals(2500, r.flip.profit);
		assertEquals(133, r.flip.avgBuy);
		assertEquals(300, r.flip.avgSell);
		assertEquals(3600, r.flip.holdSeconds);
		assertEquals(T0.toString(), r.flip.firstBuyTime);
		assertEquals(5, l.openQuantity(1));
	}

	@Test
	public void partialLotConsumptionKeepsExactRemainingCost()
	{
		GeState s = new GeState();
		FlipLedger l = new FlipLedger(s);
		l.buy(1, "Item", 3, 100, "a", T0); // 33.33 each
		l.sell(1, "Item", 1, 40, 0, "s1", T0);
		// remaining 2 items must carry the remaining cost (100 - 33 = 67), not 2*33
		assertEquals(67, s.lots.get("1").get(0).cost);
		FlipLedger.SellResult r = l.sell(1, "Item", 2, 100, 0, "s2", T0);
		assertEquals(33, r.flip.profit); // 100 revenue - 67 cost
		assertTrue(s.lots.isEmpty());
	}

	@Test
	public void sellingMoreThanBoughtSplitsIntoFlipAndUnmatched()
	{
		FlipLedger l = new FlipLedger(new GeState());
		l.buy(7, "Item", 5, 500, "a", T0);
		FlipLedger.SellResult r = l.sell(7, "Item", 8, 1600, 80, "s", T0.plusSeconds(10));
		assertEquals(5, r.flip.qty);
		assertEquals(3, r.unmatched.qty);
		// matched share: gross 1000, tax 50, cost 500
		assertEquals(450, r.flip.profit);
		assertEquals(50, r.flip.tax);
		// unmatched share: gross 600, tax 30
		assertEquals(30, r.unmatched.tax);
		assertEquals(570, r.unmatched.revenue);
		assertEquals(200, r.unmatched.avgSell);
	}

	@Test
	public void sellWithNoBuyIsAllUnmatched()
	{
		FlipLedger l = new FlipLedger(new GeState());
		FlipLedger.SellResult r = l.sell(9, "Item", 4, 400, 8, "s", T0);
		assertNull(r.flip);
		assertEquals(4, r.unmatched.qty);
		assertEquals(392, r.unmatched.revenue);
	}

	@Test
	public void consecutiveFillsOfOneOfferShareALot()
	{
		GeState s = new GeState();
		FlipLedger l = new FlipLedger(s);
		l.buy(1, "Item", 2, 200, "offer", T0);
		l.buy(1, "Item", 3, 330, "offer", T0.plusSeconds(5));
		assertEquals(1, s.lots.get("1").size());
		assertEquals(5, s.lots.get("1").get(0).qty);
		assertEquals(530, s.lots.get("1").get(0).cost);
		l.buy(1, "Item", 1, 100, "other", T0.plusSeconds(9));
		assertEquals(2, s.lots.get("1").size());
	}

	@Test
	public void losingFlipHasNegativeProfitAndRoi()
	{
		FlipLedger l = new FlipLedger(new GeState());
		l.buy(1, "Item", 10, 1000, "a", T0);
		FlipLedger.SellResult r = l.sell(1, "Item", 10, 900, 0, "s", T0);
		assertEquals(-100, r.flip.profit);
		assertEquals(-10.0, r.flip.roiPercent, 0.001);
	}
}
