package com.runegit.ge;

import com.runegit.data.AccountSession;
import com.runegit.data.Models.GeFill;
import com.runegit.data.Models.GeOfferEvent;
import com.runegit.data.Models.GeState;
import com.runegit.data.Models.SlotState;
import java.time.Instant;
import net.runelite.api.GrandExchangeOfferState;

/**
 * Turns raw GE slot updates into fills, offer lifecycle events and FIFO-matched flips.
 * <p>
 * The game re-sends the state of every slot at login and on world hops, and clears them client-side while logging in.
 * So, like RuneLite's own Grand Exchange plugin, we persist what each slot looked like last time and only act on the
 * difference. An update only counts as a continuation of the saved offer if item, price, quantity and side match;
 * otherwise it is a new offer and its whole filled amount is new.
 * <p>
 * Pure logic: it takes plain values (no RuneLite client), so it is unit-tested directly.
 */
public class GeTracker
{
	/** Immutable copy of the data in a {@code GrandExchangeOffer}. */
	public static class OfferView
	{
		public final int slot;
		public final int itemId;
		public final String itemName;
		public final int totalQty;
		public final int qtySold;
		public final long price;
		public final long spent;
		public final GrandExchangeOfferState state;

		public OfferView(int slot, int itemId, String itemName, int totalQty, int qtySold, long price, long spent,
			GrandExchangeOfferState state)
		{
			this.slot = slot;
			this.itemId = itemId;
			this.itemName = itemName;
			this.totalQty = totalQty;
			this.qtySold = qtySold;
			this.price = price;
			this.spent = spent;
			this.state = state;
		}
	}

	public static class TaxSettings
	{
		public final boolean enabled;
		public final int percent;

		public TaxSettings(boolean enabled, int percent)
		{
			this.enabled = enabled;
			this.percent = percent;
		}
	}

	private final AccountSession session;
	private final FlipLedger ledger;

	public GeTracker(AccountSession session)
	{
		this.session = session;
		this.ledger = new FlipLedger(session.geState());
	}

	/**
	 * @param loggedIn whether the client is in the LOGGED_IN state (EMPTY updates otherwise are the client clearing slots)
	 * @param replay   true shortly after login/hop, when the game re-sends existing offers: fills found now are flagged
	 *                 as having happened while we were not watching
	 */
	public void onOffer(OfferView o, boolean loggedIn, boolean replay, Instant now, TaxSettings tax)
	{
		if (o.slot < 0 || o.slot >= 8)
		{
			return;
		}
		synchronized (session)
		{
			GeState ge = session.geState();
			GrandExchangeOfferState st = o.state;

			if (st == GrandExchangeOfferState.EMPTY)
			{
				if (loggedIn && ge.slots[o.slot] != null)
				{
					ge.slots[o.slot] = null;
					session.markDirty();
				}
				return;
			}

			boolean buy = st == GrandExchangeOfferState.BUYING || st == GrandExchangeOfferState.BOUGHT
				|| st == GrandExchangeOfferState.CANCELLED_BUY;
			boolean cancelled = st == GrandExchangeOfferState.CANCELLED_BUY || st == GrandExchangeOfferState.CANCELLED_SELL;
			boolean complete = st == GrandExchangeOfferState.BOUGHT || st == GrandExchangeOfferState.SOLD;
			String side = buy ? "BUY" : "SELL";

			SlotState saved = ge.slots[o.slot];
			boolean same = saved != null && saved.itemId == o.itemId && saved.price == o.price
				&& saved.totalQty == o.totalQty && saved.buy == buy;
			String offerId = same ? saved.offerId : (now.getEpochSecond() + "-" + (buy ? "B" : "S") + o.slot);
			int prevSold = same ? saved.qtySold : 0;
			long prevSpent = same ? saved.spent : 0;
			boolean stateChanged = !same || !st.name().equals(saved.state);

			// Lifecycle events
			if (!same)
			{
				boolean placed = !replay && o.qtySold == 0
					&& (st == GrandExchangeOfferState.BUYING || st == GrandExchangeOfferState.SELLING);
				session.recordOffer(offerEvent(o, offerId, side, placed ? "PLACED" : "SEEN", now), now);
			}
			if (cancelled && stateChanged)
			{
				session.recordOffer(offerEvent(o, offerId, side, "CANCELLED", now), now);
			}
			else if (complete && stateChanged)
			{
				session.recordOffer(offerEvent(o, offerId, side, "COMPLETED", now), now);
			}

			// Fill
			int dq = o.qtySold - prevSold;
			long ds = o.spent - prevSpent;
			if (dq > 0 && ds >= 0)
			{
				recordFill(o, offerId, side, buy, dq, ds, replay, now, tax);
			}

			SlotState ns = new SlotState();
			ns.itemId = o.itemId;
			ns.totalQty = o.totalQty;
			ns.qtySold = o.qtySold;
			ns.price = o.price;
			ns.spent = o.spent;
			ns.buy = buy;
			ns.state = st.name();
			ns.offerId = offerId;
			ge.slots[o.slot] = ns;
			session.markDirty();
		}
	}

	private void recordFill(OfferView o, String offerId, String side, boolean buy, int dq, long ds, boolean replay,
		Instant now, TaxSettings tax)
	{
		GeFill f = new GeFill();
		f.time = now.toString();
		f.offerId = offerId;
		f.slot = o.slot;
		f.side = side;
		f.itemId = o.itemId;
		f.item = o.itemName;
		f.qty = dq;
		f.total = ds;
		f.unitPrice = ds / dq;
		f.offerPrice = o.price;
		f.offerQty = o.totalQty;
		f.filledQty = o.qtySold;
		f.state = o.state.name();
		f.offline = replay;
		f.tax = !buy && tax.enabled ? GeTax.total(o.itemName, f.unitPrice, dq, tax.percent) : 0;
		session.recordFill(f, now);

		if (buy)
		{
			ledger.buy(o.itemId, o.itemName, dq, ds, offerId, now);
			return;
		}
		FlipLedger.SellResult r = ledger.sell(o.itemId, o.itemName, dq, ds, f.tax, offerId, now);
		if (r.flip != null)
		{
			session.recordFlip(r.flip, now);
		}
		if (r.unmatched != null)
		{
			session.recordUnmatched(r.unmatched, now);
		}
	}

	private static GeOfferEvent offerEvent(OfferView o, String offerId, String side, String event, Instant now)
	{
		GeOfferEvent e = new GeOfferEvent();
		e.time = now.toString();
		e.offerId = offerId;
		e.event = event;
		e.slot = o.slot;
		e.side = side;
		e.itemId = o.itemId;
		e.item = o.itemName;
		e.qty = o.totalQty;
		e.price = o.price;
		return e;
	}
}
