package com.runegit.data;

import com.runegit.data.Models.DayLog;
import com.runegit.data.Models.DaySummary;
import com.runegit.data.Models.FlipRecord;
import com.runegit.data.Models.GameEvent;
import com.runegit.data.Models.GeFill;
import com.runegit.data.Models.GeOfferEvent;
import com.runegit.data.Models.GeState;
import com.runegit.data.Models.HourStats;
import com.runegit.data.Models.ItemAgg;
import com.runegit.data.Models.LootRecord;
import com.runegit.data.Models.PosSample;
import com.runegit.data.Models.Session;
import com.runegit.data.Models.SkillDay;
import com.runegit.data.Models.SourceAgg;
import com.runegit.data.Models.Totals;
import com.runegit.data.Models.UnmatchedSale;
import com.runegit.data.Models.WealthSample;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;

/**
 * Everything recorded for one account: today's day log, lifetime totals and the GE tracking state. Trackers call the
 * {@code record*} methods from the client thread, the flush loop calls {@link #flush} from a background thread, so
 * every method is synchronized on this object.
 * <p>
 * On-disk layout under the store root, per account folder:
 * <pre>
 *   days/YYYY-MM-DD.json   one file per day: summary + every event of that day
 *   totals.json            lifetime aggregates
 *   ge_state.json          GE slot state + open FIFO lots (needed to keep flips matched across restarts)
 *   snapshot.json          latest character snapshot (written by the plugin)
 *   bank.json, quests.json written by the plugin when they change
 * </pre>
 */
@Slf4j
public class AccountSession
{
	private final DataStore store;
	private final String account;
	private final String prefix;
	private final Supplier<ZoneId> zoneSupplier;
	private final Totals totals;
	private final GeState ge;
	private DayLog day;
	private Session current;
	private boolean dirty;

	public AccountSession(DataStore store, String account, Supplier<ZoneId> zoneSupplier, Instant now)
	{
		this.store = store;
		this.account = account;
		this.prefix = account + "/";
		this.zoneSupplier = zoneSupplier;

		Totals t = store.read(prefix + "totals.json", Totals.class);
		if (t == null)
		{
			t = new Totals();
			t.firstSeen = now.toString();
		}
		t.account = account;
		this.totals = t;

		GeState g = store.read(prefix + "ge_state.json", GeState.class);
		if (g == null)
		{
			g = new GeState();
		}
		if (g.slots == null || g.slots.length != 8)
		{
			Models.SlotState[] fixed = new Models.SlotState[8];
			if (g.slots != null)
			{
				System.arraycopy(g.slots, 0, fixed, 0, Math.min(8, g.slots.length));
			}
			g.slots = fixed;
		}
		this.ge = g;
		this.day = loadDay(now);
	}

	public String getAccount()
	{
		return account;
	}

	public synchronized GeState geState()
	{
		return ge;
	}

	/** For code that edits {@link #geState()} directly. */
	public synchronized void markDirty()
	{
		dirty = true;
	}

	// ------------------------------------------------------------------ day handling

	private String dateOf(Instant now)
	{
		return LocalDate.ofInstant(now, zoneSupplier.get()).toString();
	}

	private DayLog loadDay(Instant now)
	{
		String date = dateOf(now);
		DayLog d = store.read(prefix + "days/" + date + ".json", DayLog.class);
		if (d == null)
		{
			d = new DayLog();
		}
		d.date = date;
		d.account = account;
		d.timezone = zoneSupplier.get().getId();
		if (d.summary == null)
		{
			d.summary = new DaySummary();
		}
		return d;
	}

	/** Returns today's log for modification: rolls the day over if needed and marks the log dirty. */
	private DayLog day(Instant now)
	{
		DayLog d = rollover(now);
		dirty = true;
		return d;
	}

	/** Rolls over to a new file at midnight (in the configured timezone) without marking anything dirty. */
	private DayLog rollover(Instant now)
	{
		if (!dateOf(now).equals(day.date))
		{
			flushLocked(now);
			day = loadDay(now);
			if (current != null)
			{
				// Still logged in across midnight: the session continues in the new day's file.
				Session cont = new Session();
				cont.start = now.toString();
				cont.end = now.toString();
				cont.world = current.world;
				day.sessions.add(cont);
				current = cont;
				dirty = true;
			}
		}
		return day;
	}

	private HourStats hour(Instant now)
	{
		String h = String.format("%02d", ZonedDateTime.ofInstant(now, zoneSupplier.get()).getHour());
		return day(now).hourly.computeIfAbsent(h, k -> new HourStats());
	}

	// ------------------------------------------------------------------ sessions

	public synchronized void beginSession(Instant now, int world)
	{
		DayLog d = day(now);
		Session s = new Session();
		s.start = now.toString();
		s.end = now.toString();
		s.world = world;
		d.sessions.add(s);
		current = s;
		totals.lastSeen = now.toString();
	}

	public synchronized void endSession(Instant now)
	{
		if (current != null)
		{
			day(now);
			current.end = now.toString();
			current = null;
		}
		totals.lastSeen = now.toString();
		dirty = true;
	}

	/** Cheap heartbeat so a crash still leaves a sensible session end time. */
	public synchronized void touch(Instant now)
	{
		if (current != null)
		{
			current.end = now.toString();
			totals.lastSeen = now.toString();
			dirty = true;
		}
	}

	public synchronized void addPlayTick(Instant now)
	{
		day(now).summary.playTicks++;
		totals.playTicks++;
	}

	// ------------------------------------------------------------------ Grand Exchange

	public synchronized void recordOffer(GeOfferEvent e, Instant now)
	{
		day(now).geOffers.add(e);
	}

	public synchronized void recordFill(GeFill f, Instant now)
	{
		DaySummary s = day(now).summary;
		day.geFills.add(f);
		if ("BUY".equals(f.side))
		{
			s.geBoughtGp += f.total;
			totals.geBoughtGp += f.total;
		}
		else
		{
			s.geSoldGp += f.total;
			totals.geSoldGp += f.total;
		}
	}

	public synchronized void recordFlip(FlipRecord f, Instant now)
	{
		DaySummary s = day(now).summary;
		day.flips.add(f);
		s.flips++;
		s.geProfit += f.profit;
		s.geTax += f.tax;
		totals.flips++;
		totals.geProfit += f.profit;
		totals.geTax += f.tax;
		hour(now).geProfit += f.profit;
		addItemAgg(day.flipItems, f);
		addItemAgg(totals.flipItems, f);
	}

	private static void addItemAgg(java.util.Map<String, ItemAgg> map, FlipRecord f)
	{
		ItemAgg a = map.computeIfAbsent(Integer.toString(f.itemId), k -> new ItemAgg());
		a.name = f.item;
		a.qty += f.qty;
		a.profit += f.profit;
		a.tax += f.tax;
		a.flips++;
	}

	public synchronized void recordUnmatched(UnmatchedSale u, Instant now)
	{
		DaySummary s = day(now).summary;
		day.unmatchedSales.add(u);
		s.geTax += u.tax;
		totals.geTax += u.tax;
	}

	// ------------------------------------------------------------------ XP / levels / events

	public synchronized void recordXp(String skill, long gained, int xp, int level, Instant now)
	{
		DayLog d = day(now);
		SkillDay sd = d.skills.get(skill);
		if (sd == null)
		{
			sd = new SkillDay();
			sd.startLevel = level;
			d.skills.put(skill, sd);
		}
		sd.xpGained += gained;
		sd.endXp = xp;
		sd.endLevel = level;
		d.summary.xpGained += gained;
		totals.xpGained += gained;
		totals.xpBySkill.merge(skill, gained, Long::sum);
		hour(now).xp += gained;
	}

	public synchronized void recordLevelUp(GameEvent e, Instant now)
	{
		day(now).summary.levelUps++;
		totals.levelUps++;
		day.events.add(e);
	}

	public synchronized void recordEvent(GameEvent e, Instant now)
	{
		DayLog d = day(now);
		d.events.add(e);
		switch (e.type)
		{
			case "DEATH":
				d.summary.deaths++;
				totals.deaths++;
				break;
			case "COLLECTION_LOG":
				totals.collectionLogItems++;
				break;
			case "PET":
				totals.pets++;
				break;
			default:
				break;
		}
	}

	public synchronized void recordKillCount(String name, int count, Instant now)
	{
		totals.killCounts.put(name, count);
		dirty = true;
	}

	public synchronized void recordLoot(LootRecord r, Instant now)
	{
		DayLog d = day(now);
		d.loot.add(r);
		boolean kill = "NPC".equals(r.type) || "PLAYER".equals(r.type);
		d.summary.lootValue += r.value;
		totals.lootValue += r.value;
		hour(now).lootValue += r.value;
		SourceAgg src = totals.sources.computeIfAbsent(r.source, k -> new SourceAgg());
		src.drops++;
		src.lootValue += r.value;
		if (kill)
		{
			d.summary.kills += r.kills;
			totals.kills += r.kills;
			src.kills += r.kills;
			hour(now).kills += r.kills;
		}
	}

	// ------------------------------------------------------------------ movement / wealth

	public synchronized void addSteps(int steps, boolean teleported, Instant now)
	{
		DaySummary s = day(now).summary;
		if (steps > 0)
		{
			s.steps += steps;
			totals.steps += steps;
			hour(now).steps += steps;
		}
		if (teleported)
		{
			s.teleports++;
			totals.teleports++;
		}
	}

	public synchronized void addPosition(PosSample p, Instant now)
	{
		day(now).positions.add(p);
	}

	public synchronized void addWealth(WealthSample w, Instant now)
	{
		day(now).wealth.add(w);
	}

	// ------------------------------------------------------------------ persistence

	/** Writes any pending changes. Returns true if anything was written to disk. */
	public synchronized boolean flush(Instant now)
	{
		return flushLocked(now);
	}

	private boolean flushLocked(Instant now)
	{
		if (!dirty)
		{
			return false;
		}
		dirty = false;
		day.summary.playSeconds = Math.round(day.summary.playTicks * 0.6 * 10) / 10.0;
		boolean changed = store.writeJson(prefix + "days/" + day.date + ".json", day);
		changed |= store.writeJson(prefix + "totals.json", totals);
		changed |= store.writeJson(prefix + "ge_state.json", ge);
		return changed;
	}

	/** Writes an auxiliary account file (snapshot.json, bank.json, quests.json). */
	public boolean writeAux(String fileName, Object value)
	{
		return store.writeJson(prefix + fileName, value);
	}

	/** A copy of today's summary for display. */
	public synchronized DaySummary summaryCopy(Instant now)
	{
		DaySummary src = rollover(now).summary;
		DaySummary c = new DaySummary();
		c.geProfit = src.geProfit;
		c.geTax = src.geTax;
		c.geBoughtGp = src.geBoughtGp;
		c.geSoldGp = src.geSoldGp;
		c.flips = src.flips;
		c.lootValue = src.lootValue;
		c.kills = src.kills;
		c.xpGained = src.xpGained;
		c.levelUps = src.levelUps;
		c.deaths = src.deaths;
		c.steps = src.steps;
		c.teleports = src.teleports;
		c.playTicks = src.playTicks;
		c.playSeconds = src.playTicks * 0.6;
		return c;
	}

	public synchronized Totals totalsCopy()
	{
		Totals t = new Totals();
		t.geProfit = totals.geProfit;
		t.flips = totals.flips;
		t.kills = totals.kills;
		t.xpGained = totals.xpGained;
		t.steps = totals.steps;
		return t;
	}
}
