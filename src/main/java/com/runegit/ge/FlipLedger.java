package com.runegit.ge;

import com.runegit.data.Models.FlipRecord;
import com.runegit.data.Models.GeState;
import com.runegit.data.Models.Lot;
import com.runegit.data.Models.UnmatchedSale;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * FIFO cost-basis ledger. Every GE buy fill adds to the open lots for that item; every sell fill consumes the oldest
 * lots first and yields a {@link FlipRecord} with the realised profit. Anything sold beyond the tracked buys is
 * reported as an {@link UnmatchedSale} and not counted as profit (we do not know what it cost).
 * <p>
 * Costs are kept as lot totals rather than per-item prices, so partial consumption never drifts by rounding.
 */
public class FlipLedger
{
	public static class SellResult
	{
		public FlipRecord flip;
		public UnmatchedSale unmatched;
	}

	private final GeState state;

	public FlipLedger(GeState state)
	{
		this.state = state;
	}

	public void buy(int itemId, String item, int qty, long totalCost, String offerId, Instant time)
	{
		if (qty <= 0)
		{
			return;
		}
		List<Lot> lots = state.lots.computeIfAbsent(Integer.toString(itemId), k -> new ArrayList<>());
		Lot last = lots.isEmpty() ? null : lots.get(lots.size() - 1);
		if (last != null && offerId != null && offerId.equals(last.offerId))
		{
			// Consecutive fills of the same offer collapse into a single lot.
			last.qty += qty;
			last.cost += totalCost;
			return;
		}
		Lot lot = new Lot();
		lot.time = time.toString();
		lot.offerId = offerId;
		lot.item = item;
		lot.qty = qty;
		lot.cost = totalCost;
		lots.add(lot);
	}

	public SellResult sell(int itemId, String item, int qty, long grossTotal, long taxTotal, String offerId, Instant time)
	{
		SellResult result = new SellResult();
		if (qty <= 0)
		{
			return result;
		}
		List<Lot> lots = state.lots.get(Integer.toString(itemId));
		int remaining = qty;
		long cost = 0;
		Instant firstBuy = null;
		if (lots != null)
		{
			while (remaining > 0 && !lots.isEmpty())
			{
				Lot lot = lots.get(0);
				int take = Math.min(lot.qty, remaining);
				long takeCost = take == lot.qty ? lot.cost : Math.round((double) lot.cost * take / lot.qty);
				cost += takeCost;
				lot.qty -= take;
				lot.cost -= takeCost;
				remaining -= take;
				Instant lotTime = parse(lot.time);
				if (lotTime != null && (firstBuy == null || lotTime.isBefore(firstBuy)))
				{
					firstBuy = lotTime;
				}
				if (lot.qty <= 0)
				{
					lots.remove(0);
				}
			}
			if (lots.isEmpty())
			{
				state.lots.remove(Integer.toString(itemId));
			}
		}

		int matched = qty - remaining;
		long grossMatched = matched == qty ? grossTotal : Math.round((double) grossTotal * matched / qty);
		long taxMatched = matched == qty ? taxTotal : Math.round((double) taxTotal * matched / qty);

		if (matched > 0)
		{
			FlipRecord f = new FlipRecord();
			f.time = time.toString();
			f.firstBuyTime = firstBuy == null ? null : firstBuy.toString();
			f.offerId = offerId;
			f.itemId = itemId;
			f.item = item;
			f.qty = matched;
			f.avgBuy = Math.round((double) cost / matched);
			f.avgSell = Math.round((double) grossMatched / matched);
			f.tax = taxMatched;
			f.profit = grossMatched - taxMatched - cost;
			f.roiPercent = cost > 0 ? Math.round(f.profit * 10000.0 / cost) / 100.0 : 0;
			f.holdSeconds = firstBuy == null ? 0 : Math.max(0, Duration.between(firstBuy, time).getSeconds());
			result.flip = f;
		}
		if (remaining > 0)
		{
			long grossLeft = grossTotal - grossMatched;
			long taxLeft = taxTotal - taxMatched;
			UnmatchedSale u = new UnmatchedSale();
			u.time = time.toString();
			u.offerId = offerId;
			u.itemId = itemId;
			u.item = item;
			u.qty = remaining;
			u.avgSell = Math.round((double) grossLeft / remaining);
			u.tax = taxLeft;
			u.revenue = grossLeft - taxLeft;
			result.unmatched = u;
		}
		return result;
	}

	/** Items currently held in open lots (bought through the GE and not yet sold). */
	public int openQuantity(int itemId)
	{
		List<Lot> lots = state.lots.get(Integer.toString(itemId));
		int total = 0;
		if (lots != null)
		{
			for (Lot l : lots)
			{
				total += l.qty;
			}
		}
		return total;
	}

	private static Instant parse(String s)
	{
		try
		{
			return s == null ? null : Instant.parse(s);
		}
		catch (RuntimeException ex)
		{
			return null;
		}
	}
}
