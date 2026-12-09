package com.runegit.sync;

import com.runegit.data.DataStore;
import com.runegit.data.GitSha;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import lombok.extern.slf4j.Slf4j;

/**
 * Decides which local files differ from what was last pushed and pushes them as one commit.
 * <p>
 * "Last pushed" is a map of repo path -> git blob sha kept in a small state file outside the data directory (so it is
 * never itself pushed). Comparing blob shas means a file is only re-uploaded when its content really changed, and
 * data written while offline or before a crash is picked up on the next sync automatically.
 */
@Slf4j
public class SyncManager
{
	public static class State
	{
		/** apiBase|repo|branch the map below refers to; a different target starts from scratch. */
		public String target;
		public Map<String, String> uploaded = new HashMap<>();
	}

	public static class Status
	{
		public final boolean ok;
		public final String message;
		public final Instant time;

		Status(boolean ok, String message, Instant time)
		{
			this.ok = ok;
			this.message = message;
			this.time = time;
		}
	}

	private static final String STATE_FILE = "sync_state.json";

	private final DataStore data;
	private final DataStore stateStore;
	private final GitHubClient github;
	private volatile Status lastStatus;
	private volatile Instant lastSuccess;

	public SyncManager(DataStore data, DataStore stateStore, GitHubClient github)
	{
		this.data = data;
		this.stateStore = stateStore;
		this.github = github;
	}

	public Status getLastStatus()
	{
		return lastStatus;
	}

	public Instant getLastSuccess()
	{
		return lastSuccess;
	}

	/** Normalises the configured repo folder: forward slashes, no leading/trailing slash, no "..". */
	public static String cleanFolder(String folder)
	{
		if (folder == null)
		{
			return "";
		}
		StringBuilder sb = new StringBuilder();
		for (String part : folder.trim().replace('\\', '/').split("/"))
		{
			String p = part.trim();
			if (p.isEmpty() || p.equals(".") || p.equals(".."))
			{
				continue;
			}
			if (sb.length() > 0)
			{
				sb.append('/');
			}
			sb.append(p);
		}
		return sb.toString();
	}

	static String repoPath(String folder, String rel)
	{
		return folder.isEmpty() ? rel : folder + "/" + rel;
	}

	private State loadState(GitHubClient.Settings s)
	{
		String target = s.apiBase + "|" + s.repo + "|" + s.branch;
		State st = stateStore.read(STATE_FILE, State.class);
		if (st == null || st.uploaded == null || !target.equals(st.target))
		{
			st = new State();
			st.target = target;
		}
		return st;
	}

	/** Number of local files that differ from what was last pushed to the configured target. */
	public synchronized int pendingCount(GitHubClient.Settings s, String folder)
	{
		State st = loadState(s);
		int n = 0;
		for (Map.Entry<String, String> e : data.shas().entrySet())
		{
			if (!e.getValue().equals(st.uploaded.get(repoPath(cleanFolder(folder), e.getKey()))))
			{
				n++;
			}
		}
		return n;
	}

	/** Forget what was pushed, so the next sync re-uploads every file (use after wiping the repo). */
	public synchronized void forgetUploaded()
	{
		State st = new State();
		stateStore.writeJson(STATE_FILE, st);
	}

	public synchronized GitHubClient.Result sync(GitHubClient.Settings s, String folderSetting, Instant now)
	{
		String problem = s.validate();
		if (problem != null)
		{
			return record(GitHubClient.Result.fail(problem), now);
		}
		String folder = cleanFolder(folderSetting);
		State st = loadState(s);

		Map<String, String> contents = new LinkedHashMap<>();
		Map<String, String> shas = new HashMap<>();
		Set<String> accounts = new TreeSet<>();
		Map<String, String> sortedPending = new TreeMap<>();
		for (Map.Entry<String, String> e : data.shas().entrySet())
		{
			String rp = repoPath(folder, e.getKey());
			if (!e.getValue().equals(st.uploaded.get(rp)))
			{
				sortedPending.put(rp, e.getKey());
			}
		}
		for (Map.Entry<String, String> e : sortedPending.entrySet())
		{
			String text = data.readText(e.getValue());
			if (text == null)
			{
				continue;
			}
			contents.put(e.getKey(), text);
			shas.put(e.getKey(), GitSha.blob(text));
			int slash = e.getValue().indexOf('/');
			accounts.add(slash > 0 ? e.getValue().substring(0, slash) : e.getValue());
		}
		if (contents.isEmpty())
		{
			return record(GitHubClient.Result.ok("Up to date, nothing to push"), now);
		}

		String message = "RuneGit: update " + String.join(", ", accounts) + " (" + contents.size() + " file"
			+ (contents.size() == 1 ? "" : "s") + ", " + now.toString().substring(0, 16).replace('T', ' ') + " UTC)";
		GitHubClient.Result r = github.commit(s, contents, message);
		if (r.ok)
		{
			st.uploaded.putAll(shas);
			stateStore.writeJson(STATE_FILE, st);
		}
		return record(r, now);
	}

	private GitHubClient.Result record(GitHubClient.Result r, Instant now)
	{
		lastStatus = new Status(r.ok, r.message, now);
		if (r.ok)
		{
			lastSuccess = now;
		}
		else
		{
			log.warn("Sync failed: {}", r.message);
		}
		return r;
	}
}
