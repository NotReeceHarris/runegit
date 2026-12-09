package com.runegit.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import okhttp3.OkHttpClient;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public class GitHubClientTest
{
	private MockGitHub gh;
	private GitHubClient client;

	@Before
	public void setUp() throws Exception
	{
		gh = new MockGitHub();
		client = new GitHubClient(new OkHttpClient(), new Gson());
		gh.seed("main", Collections.singletonMap("README.md", "hi"));
	}

	@After
	public void tearDown()
	{
		gh.close();
	}

	private static Map<String, String> files(String... kv)
	{
		Map<String, String> m = new LinkedHashMap<>();
		for (int i = 0; i < kv.length; i += 2)
		{
			m.put(kv[i], kv[i + 1]);
		}
		return m;
	}

	@Test
	public void commitsAllFilesAsOneCommitOnTopOfHead()
	{
		String oldHead = gh.refs.get("main");
		GitHubClient.Result r = client.commit(gh.settings("main"),
			files("acct/totals.json", "{\"a\":1}\n", "acct/days/2026-12-09.json", "{}\n"), "my message");

		assertTrue(r.message, r.ok);
		assertEquals(2, r.files);
		assertEquals(2, gh.commits.size());
		MockGitHub.Commit c = gh.head("main");
		assertEquals(r.commitSha, c.sha);
		assertEquals(Collections.singletonList(oldHead), c.parents);
		assertEquals("my message", c.message);
		Map<String, String> tree = gh.headFiles("main");
		assertEquals("hi", tree.get("README.md"));
		assertEquals("{\"a\":1}\n", tree.get("acct/totals.json"));
		assertEquals("{}\n", tree.get("acct/days/2026-12-09.json"));
		// inline tree content: no per-file blob requests
		assertEquals(0, gh.count("POST", "/git/blobs"));
		assertEquals(1, gh.count("POST", "/git/commits"));
	}

	@Test
	public void everyRequestCarriesTheTokenAndNeverLeaksItElsewhere()
	{
		client.commit(gh.settings("main"), files("a.json", "{}"), "m");
		for (MockGitHub.Req req : gh.requests)
		{
			assertEquals("Bearer secret-token", req.auth);
			assertFalse("token must not be in a URL", req.path.contains("secret-token"));
			assertFalse("token must not be in a body", req.body.contains("secret-token"));
		}
	}

	@Test
	public void identicalContentCreatesNoCommit()
	{
		GitHubClient.Result r = client.commit(gh.settings("main"), files("README.md", "hi"), "m");
		assertTrue(r.ok);
		assertTrue(r.message, r.message.contains("up to date"));
		assertEquals(1, gh.commits.size());
		assertEquals(0, gh.count("POST", "/git/commits"));
	}

	@Test
	public void retriesOnTopOfNewHeadWhenBranchMovedMeanwhile()
	{
		gh.raceOnNextRefUpdates = 1;
		GitHubClient.Result r = client.commit(gh.settings("main"), files("mine.json", "{}"), "m");

		assertTrue(r.message, r.ok);
		assertEquals(2, gh.count("PATCH", "/git/refs/heads/main"));
		Map<String, String> tree = gh.headFiles("main");
		assertTrue("competing commit must be preserved", tree.containsKey("someone-else.txt"));
		assertTrue("our file must land too", tree.containsKey("mine.json"));
		assertTrue(tree.containsKey("README.md"));
	}

	@Test
	public void givesUpAfterRepeatedRaces()
	{
		gh.raceOnNextRefUpdates = 10;
		GitHubClient.Result r = client.commit(gh.settings("main"), files("mine.json", "{}"), "m");
		assertFalse(r.ok);
		assertTrue(r.message, r.message.contains("422"));
		assertEquals(3, gh.count("PATCH", "/git/refs/heads/main"));
	}

	@Test
	public void createsMissingBranchFromDefaultBranch()
	{
		String mainHead = gh.refs.get("main");
		GitHubClient.Result r = client.commit(gh.settings("runegit-data"), files("a.json", "{}"), "m");
		assertTrue(r.message, r.ok);
		assertTrue(gh.refs.containsKey("runegit-data"));
		assertEquals(mainHead, gh.head("runegit-data").parents.get(0));
		assertEquals(mainHead, gh.refs.get("main"));
		assertTrue(gh.headFiles("runegit-data").containsKey("a.json"));
	}

	@Test
	public void initialisesAnEmptyRepositoryThenCommits()
	{
		gh.refs.clear();
		gh.commits.clear();
		gh.trees.clear();
		gh.empty = true;

		GitHubClient.Result r = client.commit(gh.settings("main"), files("acct/a.json", "{}"), "m");
		assertTrue(r.message, r.ok);
		Map<String, String> tree = gh.headFiles("main");
		assertTrue(tree.containsKey("README.md"));
		assertEquals("{}", tree.get("acct/a.json"));
		assertEquals(1, gh.count("PUT", "/contents/README.md"));
	}

	@Test
	public void branchNamesWithSlashesWork()
	{
		gh.seed("data/osrs", Collections.singletonMap("x.txt", "x"));
		GitHubClient.Result r = client.commit(gh.settings("data/osrs"), files("a.json", "{}"), "m");
		assertTrue(r.message, r.ok);
		assertTrue(gh.headFiles("data/osrs").containsKey("a.json"));
	}

	@Test
	public void wrongTokenFailsCleanlyWithoutEchoingTheToken()
	{
		gh.validToken = "the-real-token";
		GitHubClient.Settings bad = new GitHubClient.Settings(gh.baseUrl, "me/data", "main", "wrong-token-123", "", "");
		GitHubClient.Result r = client.commit(bad, files("a.json", "{}"), "m");
		assertFalse(r.ok);
		assertTrue(r.message, r.message.contains("401"));
		assertFalse(r.message.contains("wrong-token-123"));
		assertEquals(1, gh.commits.size());
	}

	@Test
	public void authorAndCommitterAreSentWhenConfigured()
	{
		GitHubClient.Settings s = new GitHubClient.Settings(gh.baseUrl, "me/data", "main", gh.validToken,
			"Rune Bot", "bot@example.com");
		assertTrue(client.commit(s, files("a.json", "{}"), "m").ok);
		assertEquals("Rune Bot", gh.head("main").raw.getAsJsonObject("author").get("name").getAsString());
		assertEquals("bot@example.com", gh.head("main").raw.getAsJsonObject("committer").get("email").getAsString());
	}

	@Test
	public void noAuthorFieldsWhenNotConfigured()
	{
		assertTrue(client.commit(gh.settings("main"), files("a.json", "{}"), "m").ok);
		assertFalse(gh.head("main").raw.has("author"));
	}

	@Test
	public void bigFirstSyncIsSplitIntoSeveralTreeRequestsButOneCommit()
	{
		Map<String, String> many = new LinkedHashMap<>();
		for (int i = 0; i < 130; i++)
		{
			many.put("acct/days/d" + i + ".json", "{\"i\":" + i + "}");
		}
		GitHubClient.Result r = client.commit(gh.settings("main"), many, "m");
		assertTrue(r.message, r.ok);
		assertEquals(3, gh.treeRequests.size());
		assertEquals(1, gh.count("POST", "/git/commits"));
		assertEquals(131, gh.headFiles("main").size());
	}

	@Test
	public void unicodeContentSurvives()
	{
		assertTrue(client.commit(gh.settings("main"), files("a.json", "{\"n\":\"Zézima ☃\"}"), "m").ok);
		assertEquals("{\"n\":\"Zézima ☃\"}", gh.headFiles("main").get("a.json"));
	}

	// ---------------------------------------------------------------- testConnection

	@Test
	public void testConnectionReportsPrivateRepoAndBranch()
	{
		GitHubClient.Result r = client.testConnection(gh.settings("main"));
		assertTrue(r.message, r.ok);
		assertTrue(r.message, r.message.contains("private"));
		assertTrue(r.message, r.message.contains("branch 'main' found"));
		assertFalse(r.message.contains("PUBLIC"));
	}

	@Test
	public void testConnectionWarnsAboutPublicRepos()
	{
		gh.isPrivate = false;
		GitHubClient.Result r = client.testConnection(gh.settings("main"));
		assertTrue(r.ok);
		assertTrue(r.message, r.message.contains("PUBLIC"));
	}

	@Test
	public void testConnectionRejectsReadOnlyToken()
	{
		gh.canPush = false;
		GitHubClient.Result r = client.testConnection(gh.settings("main"));
		assertFalse(r.ok);
		assertTrue(r.message, r.message.contains("write"));
	}

	@Test
	public void testConnectionExplainsMissingRepoAndBadToken()
	{
		gh.repoExists = false;
		GitHubClient.Result missing = client.testConnection(gh.settings("main"));
		assertFalse(missing.ok);
		assertTrue(missing.message, missing.message.contains("404"));

		gh.repoExists = true;
		GitHubClient.Result bad = client.testConnection(new GitHubClient.Settings(gh.baseUrl, "me/data", "main", "nope", "", ""));
		assertFalse(bad.ok);
		assertTrue(bad.message, bad.message.contains("401"));
	}

	@Test
	public void testConnectionMentionsBranchWillBeCreated()
	{
		GitHubClient.Result r = client.testConnection(gh.settings("new-branch"));
		assertTrue(r.ok);
		assertTrue(r.message, r.message.contains("will be created"));
		assertFalse("testing must not change anything", gh.refs.containsKey("new-branch"));
		assertEquals(0, gh.count("POST", "/git/refs"));
	}

	@Test
	public void testConnectionToleratesEmptyRepo()
	{
		gh.refs.clear();
		gh.empty = true;
		GitHubClient.Result r = client.testConnection(gh.settings("main"));
		assertTrue(r.message, r.ok);
		assertTrue(r.message, r.message.contains("empty"));
	}

	@Test
	public void networkErrorsAreReportedNotThrown()
	{
		gh.close();
		GitHubClient.Result r = client.commit(gh.settings("main"), files("a.json", "{}"), "m");
		assertFalse(r.ok);
		assertNotNull(r.message);
		assertTrue(r.message, r.message.startsWith("Network error"));
		// restart something so tearDown can close it again without complaint
	}

	// ---------------------------------------------------------------- settings validation

	@Test
	public void settingsValidation()
	{
		assertEquals("Repository is not set (use owner/name)", new GitHubClient.Settings("", "", "main", "t", "", "").validate());
		assertEquals("Repository must look like owner/name", new GitHubClient.Settings("", "justaname", "main", "t", "", "").validate());
		assertEquals("Repository must look like owner/name", new GitHubClient.Settings("", "a/b/c", "main", "t", "", "").validate());
		assertEquals("Repository must look like owner/name", new GitHubClient.Settings("", "a b/c", "main", "t", "", "").validate());
		assertEquals("Access token is not set", new GitHubClient.Settings("", "a/b", "main", "  ", "", "").validate());
		assertEquals("Branch name is not valid", new GitHubClient.Settings("", "a/b", "../x", "t", "", "").validate());
		assertEquals(null, new GitHubClient.Settings("", "a/b", "", "t", "", "").validate());
		assertEquals("main", new GitHubClient.Settings("", "a/b", "", "t", "", "").branch);
		assertEquals("https://api.github.com", new GitHubClient.Settings(null, "a/b", "main", "t", "", "").apiBase);
	}

	@Test
	public void tokenIsNeverSentOverPlainHttpToARemoteHost()
	{
		String problem = new GitHubClient.Settings("http://git.example.com/api/v3", "a/b", "main", "t", "", "").validate();
		assertNotNull(problem);
		assertTrue(problem, problem.contains("https"));
		assertEquals(null, new GitHubClient.Settings("https://git.example.com/api/v3", "a/b", "main", "t", "", "").validate());
		assertEquals(null, new GitHubClient.Settings("http://localhost:8080", "a/b", "main", "t", "", "").validate());
		assertEquals(null, new GitHubClient.Settings("http://127.0.0.1:8080", "a/b", "main", "t", "", "").validate());
		assertNotNull("not a url at all", new GitHubClient.Settings("not a url", "a/b", "main", "t", "", "").validate());
	}

	@Test
	public void invalidSettingsMakeNoRequests()
	{
		GitHubClient.Result r = client.commit(new GitHubClient.Settings(gh.baseUrl, "bad", "main", "t", "", ""), files("a.json", "{}"), "m");
		assertFalse(r.ok);
		assertEquals(0, gh.requests.size());
	}
}
