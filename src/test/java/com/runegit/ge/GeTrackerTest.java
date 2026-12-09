package com.runegit.ge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.runegit.TestSupport;
import com.runegit.data.AccountSession;
import com.runegit.data.DataStore;
import com.runegit.data.Models.DayLog;
import com.runegit.data.Models.DaySummary;
import com.runegit.ge.GeTracker.OfferView;
import com.runegit.ge.GeTracker.TaxSettings;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import net.runelite.api.GrandExchangeOfferState;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static net.runelite.api.GrandExchangeOfferState.BOUGHT;
import static net.runelite.api.GrandExchangeOfferState.BUYING;
import static net.runelite.api.GrandExchangeOfferState.CANCELLED_BUY;
import static net.runelite.api.GrandExchangeOfferState.EMPTY;
import static net.runelite.api.GrandExchangeOfferState.SELLING;
import static net.runelite.api.GrandExchangeOfferState.SOLD;

public class GeTrackerTest
{
	private static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");
	private static final TaxSettings TAX = new TaxSettings(true, 2);
	private static final TaxSettings NO_TAX = new TaxSettings(false, 2);

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private DataStore store;
	private AccountSession session;
	private GeTracker tracker;

	@Before
	public void setUp()
	{
		store = new DataStore(TestSupport.root(tmp.getRoot()), new Gson());
		session = new AccountSession(store, "tester", () -> ZoneOffset.UTC, T0);
		tracker = new GeTracker(session);
	}

	private static OfferView whip(int slot, int total, int sold, long price, long spent, GrandExchangeOfferState st)
	{
		return new OfferView(slot, 4151, "Abyssal whip", total, sold, price, spent, st);
	}

	private void live(OfferView o, Instant t)
	{
		tracker.onOffer(o, true, false, t, TAX);
	}

	private DayLog flushAndReadDay()
	{
		session.flush(T0);
		DayLog d = store.read("tester/days/2026-12-09.json", DayLog.class);
		assertNotNull(d);
		return d;
	}

	@Test
	public void fullBuyThenSellProducesFlipWithTax()
	{
		live(whip(0, 10, 0, 1000, 0, BUYING), T0);
		live(whip(0, 10, 4, 1000, 3_960, BUYING), T0.plusSeconds(30));
		live(whip(0, 10, 10, 1000, 9_900, BOUGHT), T0.plusSeconds(60));
		live(new OfferView(0, 0, "", 0, 0, 0, 0, EMPTY), T0.plusSeconds(90));

		live(whip(1, 10, 0, 1100, 0, SELLING), T0.plusSeconds(120));
		live(whip(1, 10, 10, 1100, 11_000, SOLD), T0.plusSeconds(180));

		DayLog d = flushAndReadDay();
		assertEquals(3, d.geFills.size());
		assertEquals("BUY", d.geFills.get(0).side);
		assertEquals(4, d.geFills.get(0).qty);
		assertEquals(990, d.geFills.get(0).unitPrice);
		assertEquals(6, d.geFills.get(1).qty);
		assertEquals(5_940, d.geFills.get(1).total);
		assertEquals(10, d.geFills.get(1).filledQty);

		assertEquals(1, d.flips.size());
		// gross 11,000 - tax 220 - cost 9,900
		assertEquals(880, d.flips.get(0).profit);
		assertEquals(220, d.flips.get(0).tax);
		assertEquals(990, d.flips.get(0).avgBuy);
		assertEquals(1100, d.flips.get(0).avgSell);
		assertEquals(8.89, d.flips.get(0).roiPercent, 0.01);
		assertEquals(150, d.flips.get(0).holdSeconds); // from first buy fill (t+30)... see lot time below

		DaySummary s = d.summary;
		assertEquals(880, s.geProfit);
		assertEquals(220, s.geTax);
		assertEquals(9_900, s.geBoughtGp);
		assertEquals(11_000, s.geSoldGp);
		assertEquals(1, s.flips);
		assertEquals(880, d.flipItems.get("4151").profit);

		// lifecycle: placed buy, completed buy, placed sell, completed sell
		assertEquals("PLACED", d.geOffers.get(0).event);
		assertEquals("COMPLETED", d.geOffers.get(1).event);
		assertEquals("PLACED", d.geOffers.get(2).event);
		assertEquals("COMPLETED", d.geOffers.get(3).event);
	}

	@Test
	public void taxCanBeDisabled()
	{
		tracker.onOffer(whip(0, 10, 10, 1000, 10_000, BOUGHT), true, false, T0, NO_TAX);
		tracker.onOffer(whip(1, 10, 10, 1100, 11_000, SOLD), true, false, T0.plusSeconds(60), NO_TAX);
		DaySummary s = session.summaryCopy(T0);
		assertEquals(1_000, s.geProfit);
		assertEquals(0, s.geTax);
	}

	@Test
	public void relogReplayOfSameStateDoesNotDoubleCount()
	{
		live(whip(0, 10, 4, 1000, 3_960, BUYING), T0);

		// Logging out: the client clears the slot while not LOGGED_IN. That must not wipe our saved state.
		tracker.onOffer(new OfferView(0, 0, "", 0, 0, 0, 0, EMPTY), false, false, T0.plusSeconds(10), TAX);
		// Logging back in: the game re-sends the same state.
		tracker.onOffer(whip(0, 10, 4, 1000, 3_960, BUYING), true, true, T0.plusSeconds(20), TAX);
		// ... and again on a world hop.
		tracker.onOffer(whip(0, 10, 4, 1000, 3_960, BUYING), true, true, T0.plusSeconds(30), TAX);

		DayLog d = flushAndReadDay();
		assertEquals(1, d.geFills.size());
		assertEquals(3_960, d.summary.geBoughtGp);
	}

	@Test
	public void progressMadeWhileLoggedOutIsCountedOnceAndFlagged()
	{
		live(whip(0, 10, 4, 1000, 3_960, BUYING), T0);
		tracker.onOffer(whip(0, 10, 10, 1000, 9_900, BOUGHT), true, true, T0.plusSeconds(3600), TAX);

		DayLog d = flushAndReadDay();
		assertEquals(2, d.geFills.size());
		assertFalse(d.geFills.get(0).offline);
		assertTrue(d.geFills.get(1).offline);
		assertEquals(6, d.geFills.get(1).qty);
		assertEquals(9_900, d.summary.geBoughtGp);
	}

	@Test
	public void unknownOfferAtLoginIsCountedAsSeenNotPlaced()
	{
		tracker.onOffer(whip(2, 10, 3, 1000, 2_900, BUYING), true, true, T0, TAX);
		DayLog d = flushAndReadDay();
		assertEquals("SEEN", d.geOffers.get(0).event);
		assertEquals(1, d.geFills.size());
		assertTrue(d.geFills.get(0).offline);
	}

	@Test
	public void openLotsSurviveRestartSoLaterSellStillMatches()
	{
		live(whip(0, 10, 10, 1000, 9_900, BOUGHT), T0);
		live(new OfferView(0, 0, "", 0, 0, 0, 0, EMPTY), T0.plusSeconds(5));
		session.flush(T0);

		// "Restart": brand new session + tracker reading the same files.
		AccountSession reopened = new AccountSession(store, "tester", () -> ZoneOffset.UTC, T0.plusSeconds(7200));
		GeTracker t2 = new GeTracker(reopened);
		t2.onOffer(whip(1, 10, 10, 1200, 12_000, SOLD), true, false, T0.plusSeconds(7200), TAX);

		DaySummary s = reopened.summaryCopy(T0.plusSeconds(7200));
		assertEquals(1, s.flips);
		// 12,000 - 240 tax - 9,900 cost
		assertEquals(1_860, s.geProfit);
	}

	@Test
	public void saleWithoutTrackedBuyIsNotCountedAsProfit()
	{
		live(whip(0, 5, 5, 2000, 10_000, SOLD), T0);
		DayLog d = flushAndReadDay();
		assertEquals(0, d.flips.size());
		assertEquals(1, d.unmatchedSales.size());
		assertEquals(5, d.unmatchedSales.get(0).qty);
		assertEquals(0, d.summary.geProfit);
		assertEquals(10_000, d.summary.geSoldGp);
		assertEquals(200, d.summary.geTax);
	}

	@Test
	public void cancelWithPartialFillIsRecordedOnceWithoutExtraFill()
	{
		live(whip(0, 10, 0, 1000, 0, BUYING), T0);
		live(whip(0, 10, 3, 1000, 2_970, BUYING), T0.plusSeconds(10));
		live(whip(0, 10, 3, 1000, 2_970, CANCELLED_BUY), T0.plusSeconds(20));
		// Duplicate cancel event (e.g. world hop) is ignored.
		tracker.onOffer(whip(0, 10, 3, 1000, 2_970, CANCELLED_BUY), true, true, T0.plusSeconds(30), TAX);

		DayLog d = flushAndReadDay();
		assertEquals(1, d.geFills.size());
		assertEquals(2_970, d.summary.geBoughtGp);
		long cancels = d.geOffers.stream().filter(e -> e.event.equals("CANCELLED")).count();
		assertEquals(1, cancels);
	}

	@Test
	public void reusingASlotForADifferentOfferStartsFromZero()
	{
		live(whip(0, 10, 10, 1000, 10_000, BOUGHT), T0);
		// Same slot, different item, partially filled when first seen.
		live(new OfferView(0, 561, "Nature rune", 100, 40, 200, 8_000, BUYING), T0.plusSeconds(10));

		DayLog d = flushAndReadDay();
		assertEquals(2, d.geFills.size());
		assertEquals(40, d.geFills.get(1).qty);
		assertEquals(8_000, d.geFills.get(1).total);
	}

	@Test
	public void sameItemAndPriceInNewOfferAfterClearIsNotConfusedWithOldOne()
	{
		live(whip(0, 10, 10, 1000, 10_000, BOUGHT), T0);
		live(new OfferView(0, 0, "", 0, 0, 0, 0, EMPTY), T0.plusSeconds(5)); // collected
		live(whip(0, 10, 0, 1000, 0, BUYING), T0.plusSeconds(10));
		live(whip(0, 10, 5, 1000, 5_000, BUYING), T0.plusSeconds(20));

		DayLog d = flushAndReadDay();
		assertEquals(2, d.geFills.size());
		assertEquals(5, d.geFills.get(1).qty);
		assertEquals(15_000, d.summary.geBoughtGp);
	}

	@Test
	public void invalidSlotIsIgnored() throws IOException
	{
		live(whip(9, 10, 10, 1000, 10_000, BOUGHT), T0);
		assertEquals(0, session.summaryCopy(T0).geBoughtGp);
	}
}
