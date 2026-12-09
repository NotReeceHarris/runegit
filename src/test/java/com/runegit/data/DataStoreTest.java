package com.runegit.data;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.runegit.TestSupport;
import com.runegit.data.Models.GeFill;
import com.runegit.data.Models.GeOfferEvent;
import com.runegit.data.Models.DayLog;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DataStoreTest
{
	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private DataStore store;

	@Before
	public void setUp()
	{
		store = new DataStore(TestSupport.root(tmp.getRoot()), new Gson());
	}

	@Test
	public void blobShaMatchesGitHashObject()
	{
		// `echo "hello world" | git hash-object --stdin`
		assertEquals("3b18e512dba79e4c8300dd08aeb37f8e728b8dad", GitSha.blob("hello world\n"));
		// empty blob
		assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391", GitSha.blob(""));
	}

	@Test
	public void writeIsSkippedWhenContentUnchanged()
	{
		assertTrue(store.writeText("acct/a.json", "{}\n"));
		assertFalse(store.writeText("acct/a.json", "{}\n"));
		assertTrue(store.writeText("acct/a.json", "{\"x\":1}\n"));
		assertEquals("{\"x\":1}\n", store.readText("acct/a.json"));
	}

	@Test
	public void writesNestedPathsAndLeavesNoTempFile() throws Exception
	{
		assertTrue(store.writeText("acct/days/2026-12-09.json", "{}\n"));
		File day = new File(tmp.getRoot(), "acct/days/2026-12-09.json");
		assertTrue(day.isFile());
		assertEquals("{}\n", new String(Files.readAllBytes(day.toPath()), StandardCharsets.UTF_8));
		assertFalse(new File(tmp.getRoot(), "acct/days/2026-12-09.json.tmp").exists());
	}

	@Test
	public void shasMatchActualFileContent() throws Exception
	{
		store.writeText("acct/a.json", "hello world\n");
		assertEquals("3b18e512dba79e4c8300dd08aeb37f8e728b8dad", store.shas().get("acct/a.json"));
	}

	@Test
	public void scanPicksUpFilesFromEarlierSessions() throws Exception
	{
		store.writeText("acct/a.json", "hello world\n");
		store.writeText("acct/days/d.json", "{}\n");

		DataStore fresh = new DataStore(TestSupport.root(tmp.getRoot()), new Gson());
		assertTrue(fresh.shas().isEmpty());
		fresh.scan();
		Map<String, String> shas = fresh.shas();
		assertEquals(2, shas.size());
		assertEquals(store.shas(), shas);
	}

	@Test
	public void onlyJsonFilesAreSyncable() throws Exception
	{
		store.writeText("acct/a.json", "{}\n");
		File junk = new File(tmp.getRoot(), "acct/a.json.corrupt-123");
		Files.write(junk.toPath(), "x".getBytes(StandardCharsets.UTF_8));
		File tmpFile = new File(tmp.getRoot(), "acct/b.json.tmp");
		Files.write(tmpFile.toPath(), "x".getBytes(StandardCharsets.UTF_8));

		DataStore fresh = new DataStore(TestSupport.root(tmp.getRoot()), new Gson());
		fresh.scan();
		assertEquals(1, fresh.shas().size());
		assertTrue(fresh.shas().containsKey("acct/a.json"));
	}

	@Test
	public void corruptJsonIsMovedAsideNotOverwritten() throws Exception
	{
		store.writeText("acct/totals.json", "{ this is not json");
		DataStore fresh = new DataStore(TestSupport.root(tmp.getRoot()), new Gson());
		assertNull(fresh.read("acct/totals.json", Models.Totals.class));

		File[] files = new File(tmp.getRoot(), "acct").listFiles();
		assertNotNull(files);
		boolean quarantined = false;
		for (File f : files)
		{
			if (f.getName().startsWith("totals.json.corrupt-"))
			{
				quarantined = true;
				assertEquals("{ this is not json", new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
			}
		}
		assertTrue("corrupt file should be kept for inspection", quarantined);
		assertFalse(new File(tmp.getRoot(), "acct/totals.json").exists());
	}

	@Test
	public void missingFileReadsAsNull()
	{
		assertNull(store.read("acct/none.json", Models.Totals.class));
		assertNull(store.readText("acct/none.json"));
	}

	@Test
	public void pathTraversalIsRejectedAndNothingIsWrittenOutsideTheRoot()
	{
		assertFalse(store.writeText("acct/../escape.json", "{}"));
		assertFalse(store.writeText("../escape.json", "{}"));
		assertFalse(store.writeText("/abs.json", "{}"));
		assertFalse(new File(tmp.getRoot(), "escape.json").exists());
		assertFalse(new File(tmp.getRoot().getParentFile(), "escape.json").exists());
		assertTrue(store.shas().isEmpty());
	}

	@Test
	public void jsonRoundTripKeepsFieldsAndIsPrettyPrinted()
	{
		GeFill f = new GeFill();
		f.item = "Abyssal whip";
		f.qty = 3;
		f.total = 3000;
		store.writeJson("acct/f.json", f);
		assertTrue(store.readText("acct/f.json").contains("\n  \"item\": \"Abyssal whip\""));
		GeFill back = store.read("acct/f.json", GeFill.class);
		assertEquals("Abyssal whip", back.item);
		assertEquals(3000, back.total);
	}

	// ---------------------------------------------------------------- AccountSession persistence

	@Test
	public void dayFilesRollOverAtMidnightInTheConfiguredZone()
	{
		ZoneId zone = ZoneOffset.UTC;
		Instant day1 = Instant.parse("2026-12-09T23:59:00Z");
		Instant day2 = Instant.parse("2026-12-10T00:01:00Z");
		AccountSession s = new AccountSession(store, "tester", () -> zone, day1);
		s.beginSession(day1, 301);
		s.addSteps(10, false, day1);
		s.addSteps(5, false, day2);
		s.flush(day2);

		DayLog d1 = store.read("tester/days/2026-12-09.json", DayLog.class);
		DayLog d2 = store.read("tester/days/2026-12-10.json", DayLog.class);
		assertEquals(10, d1.summary.steps);
		assertEquals(5, d2.summary.steps);
		// The login session that spans midnight continues in the second file.
		assertEquals(1, d1.sessions.size());
		assertEquals(1, d2.sessions.size());
		assertEquals(301, d2.sessions.get(0).world);
	}

	@Test
	public void timezoneDecidesWhichDayAnEventBelongsTo()
	{
		Instant t = Instant.parse("2026-12-09T23:30:00Z");
		AccountSession utc = new AccountSession(store, "u", () -> ZoneOffset.UTC, t);
		utc.addSteps(1, false, t);
		utc.flush(t);
		assertNotNull(store.read("u/days/2026-12-09.json", DayLog.class));

		AccountSession plus2 = new AccountSession(store, "p", () -> ZoneOffset.ofHours(2), t);
		plus2.addSteps(1, false, t);
		plus2.flush(t);
		assertNotNull(store.read("p/days/2026-12-10.json", DayLog.class));
	}

	@Test
	public void totalsAndStateReloadOnNextSession()
	{
		Instant t = Instant.parse("2026-12-09T10:00:00Z");
		AccountSession s = new AccountSession(store, "tester", () -> ZoneOffset.UTC, t);
		s.recordXp("Attack", 100, 1100, 50, t);
		s.recordXp("Attack", 50, 1150, 50, t);
		GeOfferEvent e = new GeOfferEvent();
		e.event = "PLACED";
		s.recordOffer(e, t);
		s.flush(t);

		AccountSession again = new AccountSession(store, "tester", () -> ZoneOffset.UTC, t.plusSeconds(60));
		assertEquals(150, again.totalsCopy().xpGained);
		DayLog day = store.read("tester/days/2026-12-09.json", DayLog.class);
		assertEquals(150, day.skills.get("Attack").xpGained);
		assertEquals(1150, day.skills.get("Attack").endXp);
		assertEquals(1, day.geOffers.size());
	}

	@Test
	public void unchangedStateIsNotRewritten()
	{
		Instant t = Instant.parse("2026-12-09T10:00:00Z");
		AccountSession s = new AccountSession(store, "tester", () -> ZoneOffset.UTC, t);
		s.recordXp("Attack", 100, 1100, 50, t);
		assertTrue(s.flush(t));
		assertFalse("nothing changed since last flush", s.flush(t));
	}
}
