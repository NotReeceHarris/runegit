package com.runegit.ge;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Estimates the Grand Exchange tax ("convenience fee") on a sale.
 * <p>
 * Rules as documented on the OSRS wiki: a percentage of the sale price, rounded down per item, capped per item, and
 * not charged on sales under 50 gp or on a short list of exempt items. The rate and the exemptions are changed by
 * Jagex from time to time, so the rate is a plugin setting and everything here is an estimate; raw gross figures are
 * always stored next to the estimate so profit can be recomputed.
 */
public final class GeTax
{
	public static final long CAP_PER_ITEM = 5_000_000L;
	public static final long MIN_TAXED_PRICE = 50L;

	private static final Set<String> EXEMPT = new HashSet<>(Arrays.asList(
		"old school bond",
		"energy potion(1)", "energy potion(2)", "energy potion(3)", "energy potion(4)",
		"bronze arrow", "bronze dart", "iron arrow", "iron dart", "mind rune", "steel arrow", "steel dart",
		"bass", "bread", "cake", "cooked chicken", "cooked meat", "herring", "lobster", "mackerel", "meat pie",
		"pike", "salmon", "shrimps", "tuna",
		"ardougne teleport", "camelot teleport", "civitas illa fortis teleport", "falador teleport",
		"games necklace(8)", "kourend castle teleport", "lumbridge teleport", "ring of dueling(8)",
		"teleport to house", "varrock teleport",
		"chisel", "gardening trowel", "glassblowing pipe", "hammer", "needle", "pestle and mortar", "rake", "saw",
		"secateurs", "seed dibber", "shears", "spade", "watering can"
	));

	private GeTax()
	{
	}

	public static boolean isExempt(String itemName)
	{
		return itemName != null && EXEMPT.contains(itemName.trim().toLowerCase(Locale.ROOT));
	}

	/** Tax charged per item sold at {@code unitPrice}. */
	public static long perItem(String itemName, long unitPrice, int ratePercent)
	{
		if (ratePercent <= 0 || unitPrice < MIN_TAXED_PRICE || isExempt(itemName))
		{
			return 0;
		}
		return Math.min(CAP_PER_ITEM, unitPrice * ratePercent / 100);
	}

	/** Tax on {@code qty} items sold at {@code unitPrice} each. */
	public static long total(String itemName, long unitPrice, int qty, int ratePercent)
	{
		return perItem(itemName, unitPrice, ratePercent) * qty;
	}
}
