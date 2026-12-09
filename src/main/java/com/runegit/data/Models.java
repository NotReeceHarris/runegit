package com.runegit.data;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Plain data classes that are serialised to JSON with Gson. Field names are the JSON keys, so renaming a field is a
 * schema change: bump {@link #SCHEMA} and note it in the README.
 * <p>
 * All timestamps are ISO-8601 instants in UTC (e.g. {@code 2026-12-09T14:03:21Z}). All gp values are whole coins.
 */
public final class Models
{
	public static final int SCHEMA = 1;

	private Models()
	{
	}

	public static class Pos
	{
		public int x;
		public int y;
		public int plane;
		public int region;
		public boolean instanced;
	}

	// ---------------------------------------------------------------- Grand Exchange

	/** One increment of a GE offer filling (or being cancelled with a partial fill). */
	public static class GeFill
	{
		public String time;
		public String offerId;
		public int slot;
		/** BUY or SELL. */
		public String side;
		public int itemId;
		public String item;
		/** Items filled by this increment. */
		public int qty;
		/** Gross gp moved by this increment, as reported by the game (before any GE tax estimate). */
		public long total;
		/** total / qty, rounded down. */
		public long unitPrice;
		/** The price the offer was listed at. */
		public long offerPrice;
		public int offerQty;
		/** Quantity filled so far, after this increment. */
		public int filledQty;
		/** Offer state after this increment (BUYING, BOUGHT, SELLING, SOLD, CANCELLED_BUY, ...). */
		public String state;
		/** Estimated GE tax on this fill. Always 0 for buys. */
		public long tax;
		/** True if the fill was discovered at login (it happened while the plugin was not watching). */
		public boolean offline;
	}

	/** Offer lifecycle: PLACED, CANCELLED, COMPLETED, SEEN (found already in a slot at login). */
	public static class GeOfferEvent
	{
		public String time;
		public String offerId;
		public String event;
		public int slot;
		public String side;
		public int itemId;
		public String item;
		public int qty;
		public long price;
	}

	/** A completed (FIFO-matched) flip: some quantity bought, then sold. */
	public static class FlipRecord
	{
		/** Time of the sell fill. */
		public String time;
		/** Time of the earliest buy that was matched. */
		public String firstBuyTime;
		public String offerId;
		public int itemId;
		public String item;
		public int qty;
		public long avgBuy;
		public long avgSell;
		public long tax;
		/** (gross sell - tax) - cost. */
		public long profit;
		public double roiPercent;
		public long holdSeconds;
	}

	/** Items sold on the GE that had no matching tracked buy (bought elsewhere, drops, etc). Not counted as profit. */
	public static class UnmatchedSale
	{
		public String time;
		public String offerId;
		public int itemId;
		public String item;
		public int qty;
		public long avgSell;
		public long tax;
		public long revenue;
	}

	/** Open inventory of bought-but-not-yet-sold items for one item id. */
	public static class Lot
	{
		public String time;
		public String offerId;
		public String item;
		public int qty;
		/** Total cost of the {@link #qty} items still in this lot. */
		public long cost;
	}

	public static class SlotState
	{
		public int itemId;
		public int totalQty;
		public int qtySold;
		public long price;
		public long spent;
		public boolean buy;
		public String state;
		public String offerId;
	}

	/** Persistent GE tracking state: what each of the 8 slots looked like last time, and the open FIFO lots. */
	public static class GeState
	{
		public SlotState[] slots = new SlotState[8];
		public Map<String, List<Lot>> lots = new TreeMap<>();
	}

	// ---------------------------------------------------------------- Loot / events

	public static class LootItem
	{
		public int id;
		public String name;
		public int qty;
		/** Total GE value of the stack. */
		public long value;
	}

	public static class LootRecord
	{
		public String time;
		public String source;
		/** NPC, PLAYER, EVENT, PICKPOCKET, ... (RuneLite LootRecordType). */
		public String type;
		public int combatLevel;
		public int kills;
		public int world;
		public long value;
		public List<LootItem> items = new ArrayList<>();
		public Pos pos;
	}

	/** DEATH, LEVEL_UP, COLLECTION_LOG, PET, QUEST_COMPLETE, CLUE_COMPLETE, KILL_COUNT. */
	public static class GameEvent
	{
		public String time;
		public String type;
		public String text;
		public int world;
		public Pos pos;
	}

	public static class PosSample
	{
		public String time;
		public int x;
		public int y;
		public int plane;
		public int world;
	}

	public static class WealthSample
	{
		public String time;
		public long coins;
		public long inventory;
		public long equipment;
		public long bank;
		/** Estimated value locked in GE slots (coins reserved for buys, items/proceeds for sells). */
		public long geOffers;
		public long total;
	}

	public static class Session
	{
		public String start;
		public String end;
		public int world;
	}

	// ---------------------------------------------------------------- Aggregates

	public static class SkillDay
	{
		public long xpGained;
		public int startLevel;
		public int endLevel;
		public int endXp;
	}

	public static class HourStats
	{
		public long xp;
		public long geProfit;
		public long lootValue;
		public long steps;
		public int kills;
	}

	public static class ItemAgg
	{
		public String name;
		public long qty;
		public long profit;
		public long tax;
		public int flips;
	}

	public static class SourceAgg
	{
		public int kills;
		public int drops;
		public long lootValue;
	}

	public static class DaySummary
	{
		public long geProfit;
		public long geTax;
		public long geBoughtGp;
		public long geSoldGp;
		public int flips;
		public long lootValue;
		public int kills;
		public long xpGained;
		public int levelUps;
		public int deaths;
		public long steps;
		public int teleports;
		public long playTicks;
		/** playTicks * 0.6 */
		public double playSeconds;
	}

	public static class DayLog
	{
		public int schemaVersion = SCHEMA;
		public String date;
		public String account;
		public String timezone;
		public DaySummary summary = new DaySummary();
		public Map<String, SkillDay> skills = new TreeMap<>();
		public Map<String, ItemAgg> flipItems = new TreeMap<>();
		/** Keyed by hour of day, "00".."23", in the configured day timezone. */
		public Map<String, HourStats> hourly = new TreeMap<>();
		public List<Session> sessions = new ArrayList<>();
		public List<GeOfferEvent> geOffers = new ArrayList<>();
		public List<GeFill> geFills = new ArrayList<>();
		public List<FlipRecord> flips = new ArrayList<>();
		public List<UnmatchedSale> unmatchedSales = new ArrayList<>();
		public List<LootRecord> loot = new ArrayList<>();
		public List<GameEvent> events = new ArrayList<>();
		public List<PosSample> positions = new ArrayList<>();
		public List<WealthSample> wealth = new ArrayList<>();
	}

	public static class Totals
	{
		public int schemaVersion = SCHEMA;
		public String account;
		public String firstSeen;
		public String lastSeen;
		public long geProfit;
		public long geTax;
		public long geBoughtGp;
		public long geSoldGp;
		public int flips;
		public long lootValue;
		public int kills;
		public long xpGained;
		public int levelUps;
		public int deaths;
		public long steps;
		public int teleports;
		public long playTicks;
		public Map<String, ItemAgg> flipItems = new TreeMap<>();
		public Map<String, SourceAgg> sources = new TreeMap<>();
		public Map<String, Long> xpBySkill = new TreeMap<>();
		/** Kill counts as reported by the game ("Your X kill count is: N"). */
		public Map<String, Integer> killCounts = new TreeMap<>();
		public int collectionLogItems;
		public int pets;
	}
}
