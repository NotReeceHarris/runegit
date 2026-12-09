package com.runegit.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.runegit.TestSupport;
import com.runegit.data.DataStore;
import java.io.File;
import java.time.Instant;
import java.util.Collections;
import okhttp3.OkHttpClient;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class SyncManagerTest
{
	private static final Instant NOW = Instant.parse("2026-12-09T10:00:00Z");

	@Rule
	public TemporaryFolder tmp = new TemporaryFolder();

	private MockGitHub gh;
	private DataStore data;
	private DataStore state;
	private SyncManager sync;

	@Before
	public void setUp() throws Exception
	{
		gh = new MockGitHub();
		gh.seed("main", Collections.singletonMap("README.md", "hi"));
		File dataDir = tmp.newFolder("data");
		File stateDir = tmp.newFolder("state");
		data = new DataStore(TestSupport.root(dataDir), new Gson());
		state = new DataStore(TestSupport.root(stateDir), new Gson());
		sync = new SyncManager(data, state, new GitHubClient(new OkHttpClient(), new Gson()));
	}

	@After
	public void tearDown()
	{
		gh.close();
	}

	private GitHubClient.Result push(String folder)
	{
		return sync.sync(gh.settings("main"), folder, NOW);
	}

	@Test
	public void firstSyncPushesEverythingUnderTheFolderAndSecondDoesNothing()
	{
		data.writeText("reece/totals.json", "{\"a\":1}\n");
		data.writeText("reece/days/2026-12-09.json", "{}\n");

		GitHubClient.Result r = push("osrs");
		assertTrue(r.message, r.ok);
		assertEquals(2, r.files);
		assertEquals("{\"a\":1}\n", gh.headFiles("main").get("osrs/reece/totals.json"));
		assertEquals("{}\n", gh.headFiles("main").get("osrs/reece/days/2026-12-09.json"));
		assertTrue(gh.head("main").message, gh.head("main").message.contains("reece"));

		int requestsAfterFirst = gh.requests.size();
		GitHubClient.Result again = push("osrs");
		assertTrue(again.ok);
		assertTrue(again.message, again.message.contains("Up to date"));
		assertEquals("no network traffic when nothing changed", requestsAfterFirst, gh.requests.size());
	}

	@Test
	public void onlyChangedFilesAreUploadedAfterTheFirstSync()
	{
		data.writeText("reece/totals.json", "{\"a\":1}\n");
		data.writeText("reece/days/2026-12-09.json", "{}\n");
		assertTrue(push("").ok);

		data.writeText("reece/totals.json", "{\"a\":2}\n");
		GitHubClient.Result r = push("");
		assertTrue(r.message, r.ok);
		assertEquals(1, r.files);
		assertEquals(Collections.singletonList("reece/totals.json"), gh.treeRequests.get(gh.treeRequests.size() - 1));
		assertEquals("{\"a\":2}\n", gh.headFiles("main").get("reece/totals.json"));
	}

	@Test
	public void failedPushKeepsFilesPendingAndRetriesLater()
	{
		data.writeText("reece/totals.json", "{}\n");
		GitHubClient.Settings s = gh.settings("main");
		assertEquals(1, sync.pendingCount(s, ""));

		gh.validToken = "rotated";
		GitHubClient.Result fail = sync.sync(s, "", NOW);
		assertFalse(fail.ok);
		assertEquals(1, sync.pendingCount(s, ""));
		assertFalse(sync.getLastStatus().ok);
		assertEquals(1, gh.commits.size());

		GitHubClient.Result ok = sync.sync(gh.settings("main"), "", NOW.plusSeconds(60));
		assertTrue(ok.message, ok.ok);
		assertEquals(0, sync.pendingCount(gh.settings("main"), ""));
		assertEquals(NOW.plusSeconds(60), sync.getLastSuccess());
	}

	@Test
	public void filesFromEarlierSessionsAreNotForgotten() throws Exception
	{
		data.writeText("reece/days/2026-12-08.json", "{\"old\":true}\n");
		// New plugin session: new store instance, nothing remembered in memory except via scan().
		DataStore next = new DataStore(TestSupport.root(new File(tmp.getRoot(), "data")), new Gson());
		next.scan();
		SyncManager sm = new SyncManager(next, state, new GitHubClient(new OkHttpClient(), new Gson()));
		GitHubClient.Result r = sm.sync(gh.settings("main"), "", NOW);
		assertTrue(r.message, r.ok);
		assertEquals("{\"old\":true}\n", gh.headFiles("main").get("reece/days/2026-12-08.json"));
	}

	@Test
	public void syncedStateSurvivesRestartSoNothingIsUploadedTwice() throws Exception
	{
		data.writeText("reece/totals.json", "{}\n");
		assertTrue(push("").ok);

		DataStore next = new DataStore(TestSupport.root(new File(tmp.getRoot(), "data")), new Gson());
		next.scan();
		SyncManager sm = new SyncManager(next, state, new GitHubClient(new OkHttpClient(), new Gson()));
		int before = gh.requests.size();
		GitHubClient.Result r = sm.sync(gh.settings("main"), "", NOW);
		assertTrue(r.message.contains("Up to date"));
		assertEquals(before, gh.requests.size());
	}

	@Test
	public void switchingBranchOrRepoStartsFromScratch()
	{
		data.writeText("reece/totals.json", "{}\n");
		assertTrue(push("").ok);

		// Pending is measured against the configured target, so a different branch has nothing pushed yet.
		assertEquals(0, sync.pendingCount(gh.settings("main"), ""));
		assertEquals(1, sync.pendingCount(gh.settings("other"), ""));

		GitHubClient.Result r = sync.sync(gh.settings("other"), "", NOW);
		assertTrue(r.message, r.ok);
		// The file is sent again (the new branch was cut from main, which already has identical content,
		// so GitHub reports no change and no extra commit is made).
		assertEquals(Collections.singletonList("reece/totals.json"), gh.treeRequests.get(gh.treeRequests.size() - 1));
		assertTrue(gh.headFiles("other").containsKey("reece/totals.json"));
		assertEquals(0, sync.pendingCount(gh.settings("other"), ""));
	}

	@Test
	public void forgetUploadedMakesTheNextSyncResendEverything()
	{
		data.writeText("reece/totals.json", "{}\n");
		data.writeText("reece/ge_state.json", "{}\n");
		assertTrue(push("").ok);
		int treesBefore = gh.treeRequests.size();

		sync.forgetUploaded();
		assertEquals(2, sync.pendingCount(gh.settings("main"), ""));
		assertTrue(push("").ok);
		assertEquals(treesBefore + 1, gh.treeRequests.size());
		assertEquals(2, gh.treeRequests.get(gh.treeRequests.size() - 1).size());
	}

	@Test
	public void syncStateFileIsNeverPushedAndOnlyJsonDataIs()
	{
		data.writeText("reece/totals.json", "{}\n");
		assertTrue(push("").ok);
		for (String path : gh.headFiles("main").keySet())
		{
			assertFalse(path, path.contains("sync_state"));
			assertTrue(path, path.equals("README.md") || path.endsWith(".json"));
		}
	}

	@Test
	public void emptyDataDirectoryIsAHappyNoOp()
	{
		GitHubClient.Result r = push("");
		assertTrue(r.ok);
		assertEquals(0, gh.requests.size());
	}

	@Test
	public void folderSettingIsNormalisedAndCannotEscape()
	{
		assertEquals("", SyncManager.cleanFolder(null));
		assertEquals("", SyncManager.cleanFolder("  "));
		assertEquals("osrs", SyncManager.cleanFolder("/osrs/"));
		assertEquals("a/b", SyncManager.cleanFolder("a\\b"));
		assertEquals("a/b", SyncManager.cleanFolder("../a/./b/.."));
		assertEquals("", SyncManager.cleanFolder("../.."));
	}
}
