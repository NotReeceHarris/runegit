package com.runegit.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.runegit.TestSupport;
import com.runegit.data.AccountSession;
import com.runegit.data.DataStore;
import com.runegit.data.Models.DayLog;
import com.runegit.data.Models.GameEvent;
import com.runegit.data.Models.LootItem;
import com.runegit.data.Models.LootRecord;
import com.runegit.data.Models.PosSample;
import com.runegit.data.Models.Totals;
import com.runegit.ge.GeTracker;
import java.io.File;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import net.runelite.api.GrandExchangeOfferState;
import okhttp3.OkHttpClient;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A whole play session through tracker -> recorder -> local files -> sync -> (mock) GitHub, then read back. */
public class EndToEndTest
{
	private static final Instant T0 = Instant.parse("2026-12-09T10:00:00Z");

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	@Test
	public void sessionEndsUpAsReadableJsonInTheRepo() throws Exception
	{
		Gson gson = new Gson();
		DataStore data = new DataStore(TestSupport.root(tmp.newFolder("data")), gson);
		DataStore state = new DataStore(TestSupport.root(tmp.newFolder("state")), gson);

		AccountSession s = new AccountSession(data, "Zezima", () -> ZoneOffset.UTC, T0);
		s.beginSession(T0, 301);
		GeTracker ge = new GeTracker(s);
		GeTracker.TaxSettings tax = new GeTracker.TaxSettings(true, 2);

		// Flip: buy 100 nature runes @ 200, sell @ 230.
		ge.onOffer(new GeTracker.OfferView(0, 561, "Nature rune", 100, 0, 200, 0, GrandExchangeOfferState.BUYING), true, false, T0.plusSeconds(10), tax);
		ge.onOffer(new GeTracker.OfferView(0, 561, "Nature rune", 100, 100, 200, 19_800, GrandExchangeOfferState.BOUGHT), true, false, T0.plusSeconds(300), tax);
		ge.onOffer(new GeTracker.OfferView(0, 0, "", 0, 0, 0, 0, GrandExchangeOfferState.EMPTY), true, false, T0.plusSeconds(310), tax);
		ge.onOffer(new GeTracker.OfferView(1, 561, "Nature rune", 100, 0, 230, 0, GrandExchangeOfferState.SELLING), true, false, T0.plusSeconds(320), tax);
		ge.onOffer(new GeTracker.OfferView(1, 561, "Nature rune", 100, 100, 230, 23_000, GrandExchangeOfferState.SOLD), true, false, T0.plusSeconds(900), tax);

		// XP, steps, a kill, a trail point.
		s.recordXp("Slayer", 120, 5_000_120, 80, T0.plusSeconds(1000));
		s.addSteps(2, false, T0.plusSeconds(1001));
		s.addSteps(0, true, T0.plusSeconds(1002));
		for (int i = 0; i < 100; i++)
		{
			s.addPlayTick(T0.plusSeconds(1000 + i));
		}
		LootRecord loot = new LootRecord();
		loot.time = T0.plusSeconds(1100).toString();
		loot.source = "Abyssal demon";
		loot.type = "NPC";
		loot.kills = 1;
		loot.combatLevel = 124;
		LootItem li = new LootItem();
		li.id = 4151;
		li.name = "Abyssal whip";
		li.qty = 1;
		li.value = 1_500_000;
		loot.items.add(li);
		loot.value = li.value;
		s.recordLoot(loot, T0.plusSeconds(1100));
		GameEvent ev = new GameEvent();
		ev.time = T0.plusSeconds(1200).toString();
		ev.type = "COLLECTION_LOG";
		ev.text = "Abyssal whip";
		s.recordEvent(ev, T0.plusSeconds(1200));
		PosSample ps = new PosSample();
		ps.time = T0.plusSeconds(1300).toString();
		ps.x = 3222;
		ps.y = 3218;
		s.addPosition(ps, T0.plusSeconds(1300));
		s.recordKillCount("Abyssal demon", 50, T0.plusSeconds(1301));
		s.endSession(T0.plusSeconds(1400));
		assertTrue(s.flush(T0.plusSeconds(1400)));
		s.writeAux("snapshot.json", Collections.singletonMap("loggedIn", false));

		try (MockGitHub gh = new MockGitHub())
		{
			gh.seed("main", Collections.singletonMap("README.md", "x"));
			SyncManager sync = new SyncManager(data, state, new GitHubClient(new OkHttpClient(), gson));
			GitHubClient.Result r = sync.sync(gh.settings("main"), "osrs", T0.plusSeconds(1500));
			assertTrue(r.message, r.ok);

			String dayPath = "osrs/Zezima/days/2026-12-09.json";
			assertTrue(gh.headFiles("main").keySet().toString(), gh.headFiles("main").containsKey(dayPath));
			assertTrue(gh.headFiles("main").containsKey("osrs/Zezima/totals.json"));
			assertTrue(gh.headFiles("main").containsKey("osrs/Zezima/ge_state.json"));
			assertTrue(gh.headFiles("main").containsKey("osrs/Zezima/snapshot.json"));

			DayLog day = gson.fromJson(gh.headFiles("main").get(dayPath), DayLog.class);
			assertEquals("Zezima", day.account);
			// 23,000 gross - 400 tax (floor(230 * 2%) = 4 per item, x100) - 19,800 cost
			assertEquals(2_800, day.summary.geProfit);
			assertEquals(1, day.flips.size());
			assertEquals("Nature rune", day.flips.get(0).item);
			assertEquals(2, day.summary.steps);
			assertEquals(1, day.summary.teleports);
			assertEquals(60.0, day.summary.playSeconds, 0.001);
			assertEquals(1, day.summary.kills);
			assertEquals(1_500_000, day.summary.lootValue);
			assertEquals(120, day.skills.get("Slayer").xpGained);
			assertEquals(1, day.sessions.size());
			assertEquals(T0.plusSeconds(1400).toString(), day.sessions.get(0).end);
			assertEquals(1, day.positions.size());
			assertEquals(1, day.events.size());
			assertEquals(Collections.singleton("10"), day.hourly.keySet());
			assertEquals(2_800, day.hourly.get("10").geProfit);
			assertEquals(120, day.hourly.get("10").xp);
			assertEquals(1, day.hourly.get("10").kills);

			Totals totals = gson.fromJson(gh.headFiles("main").get("osrs/Zezima/totals.json"), Totals.class);
			assertEquals(2_800, totals.geProfit);
			assertEquals(50, (int) totals.killCounts.get("Abyssal demon"));
			assertEquals(1, totals.collectionLogItems);
			assertEquals(2_800, totals.flipItems.get("561").profit);

			System.out.println("=== SAMPLE day file ===\n" + gh.headFiles("main").get(dayPath));
		}
		assertTrue(new File(tmp.getRoot(), "data/Zezima/days/2026-12-09.json").isFile());
	}
}
