package com.runegit.sync;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Commits a batch of files to a branch through the GitHub REST "Git Data" API, so a whole sync is a single commit and
 * no local git installation or clone is needed. Works with GitHub.com and GitHub Enterprise ({@code apiBase}).
 * <p>
 * Flow: read the branch head -> build a tree on top of the head's tree -> create a commit -> fast-forward the branch.
 * If the branch moved in the meantime (422), the whole thing is retried on top of the new head.
 * <p>
 * Blocking: never call from the client thread.
 */
@Slf4j
public class GitHubClient
{
	private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
	private static final Pattern REPO = Pattern.compile("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$");
	private static final int MAX_ATTEMPTS = 3;
	/** Rough cap on file content per tree request, to keep requests small on the first big sync. */
	private static final int CHUNK_BYTES = 2_000_000;
	private static final int CHUNK_FILES = 60;

	public static final class Settings
	{
		public final String apiBase;
		public final String repo;
		public final String branch;
		public final String token;
		public final String authorName;
		public final String authorEmail;

		public Settings(String apiBase, String repo, String branch, String token, String authorName, String authorEmail)
		{
			this.apiBase = clean(apiBase).isEmpty() ? "https://api.github.com" : clean(apiBase);
			this.repo = clean(repo);
			this.branch = clean(branch).isEmpty() ? "main" : clean(branch);
			this.token = clean(token);
			this.authorName = clean(authorName);
			this.authorEmail = clean(authorEmail);
		}

		private static String clean(String s)
		{
			return s == null ? "" : s.trim();
		}

		/** Returns a human-readable problem, or null if the settings are usable. */
		public String validate()
		{
			if (repo.isEmpty())
			{
				return "Repository is not set (use owner/name)";
			}
			if (!REPO.matcher(repo).matches())
			{
				return "Repository must look like owner/name";
			}
			if (token.isEmpty())
			{
				return "Access token is not set";
			}
			if (branch.contains("..") || branch.startsWith("/") || branch.endsWith("/"))
			{
				return "Branch name is not valid";
			}
			HttpUrl url = HttpUrl.parse(apiBase);
			if (url == null)
			{
				return "API base URL is not valid";
			}
			if (!url.isHttps() && !isLoopback(url.host()))
			{
				return "API base URL must be https (the token would be sent in clear text)";
			}
			return null;
		}

		private static boolean isLoopback(String host)
		{
			return host.equals("localhost") || host.equals("127.0.0.1") || host.equals("[::1]");
		}
	}

	public static final class Result
	{
		public final boolean ok;
		public final String message;
		public final String commitSha;
		public final int files;

		Result(boolean ok, String message, String commitSha, int files)
		{
			this.ok = ok;
			this.message = message;
			this.commitSha = commitSha;
			this.files = files;
		}

		public static Result fail(String message)
		{
			return new Result(false, message, null, 0);
		}

		public static Result ok(String message)
		{
			return new Result(true, message, null, 0);
		}
	}

	private static final class Reply
	{
		final int code;
		final JsonObject json;
		final String raw;

		Reply(int code, JsonObject json, String raw)
		{
			this.code = code;
			this.json = json;
			this.raw = raw;
		}

		String message()
		{
			if (json != null && json.has("message") && json.get("message").isJsonPrimitive())
			{
				return json.get("message").getAsString();
			}
			return raw.length() > 200 ? raw.substring(0, 200) : raw;
		}
	}

	private static final class ApiException extends IOException
	{
		final int code;

		ApiException(int code, String message)
		{
			super(message);
			this.code = code;
		}
	}

	private final OkHttpClient http;
	private final Gson gson;

	public GitHubClient(OkHttpClient http, Gson gson)
	{
		this.http = http.newBuilder().callTimeout(60, TimeUnit.SECONDS).build();
		this.gson = gson;
	}

	// ------------------------------------------------------------------ public API

	public Result testConnection(Settings s)
	{
		String problem = s.validate();
		if (problem != null)
		{
			return Result.fail(problem);
		}
		try
		{
			Reply repo = call(s, "GET", url(s, ""), null);
			if (repo.code != 200)
			{
				return Result.fail(explain(repo));
			}
			boolean priv = repo.json != null && repo.json.has("private") && repo.json.get("private").getAsBoolean();
			String warn = "";
			if (repo.json != null && repo.json.has("permissions") && repo.json.get("permissions").isJsonObject())
			{
				JsonObject perms = repo.json.getAsJsonObject("permissions");
				if (perms.has("push") && !perms.get("push").getAsBoolean())
				{
					return Result.fail("Token can read " + s.repo + " but not write to it (needs Contents: read & write)");
				}
			}
			if (!priv)
			{
				warn = " WARNING: this repository is PUBLIC, so your data will be public.";
			}
			Reply ref = call(s, "GET", refUrl(s, s.branch), null);
			String branchInfo;
			if (ref.code == 200)
			{
				branchInfo = "branch '" + s.branch + "' found (" + shortSha(refSha(ref)) + ")";
			}
			else if (ref.code == 404)
			{
				branchInfo = "branch '" + s.branch + "' does not exist yet and will be created on first sync";
			}
			else if (ref.code == 409)
			{
				branchInfo = "repository is empty and will be initialised on first sync";
			}
			else
			{
				return Result.fail(explain(ref));
			}
			return Result.ok("Connected to " + s.repo + (priv ? " (private)" : " (public)") + ": " + branchInfo + "." + warn);
		}
		catch (IOException ex)
		{
			return Result.fail(describe(ex));
		}
	}

	/**
	 * Commits the given files (repo path -> UTF-8 content) in one commit. Paths are written relative to the repo root.
	 */
	public Result commit(Settings s, Map<String, String> files, String message)
	{
		String problem = s.validate();
		if (problem != null)
		{
			return Result.fail(problem);
		}
		if (files.isEmpty())
		{
			return Result.ok("Nothing to commit");
		}
		try
		{
			for (int attempt = 1; ; attempt++)
			{
				try
				{
					return commitOnce(s, files, message);
				}
				catch (ApiException ex)
				{
					boolean raced = ex.code == 422 || ex.code == 409;
					if (!raced || attempt >= MAX_ATTEMPTS)
					{
						throw ex;
					}
					log.debug("Branch moved during push, retrying ({}/{})", attempt, MAX_ATTEMPTS);
				}
			}
		}
		catch (IOException ex)
		{
			return Result.fail(describe(ex));
		}
	}

	// ------------------------------------------------------------------ commit flow

	private Result commitOnce(Settings s, Map<String, String> files, String message) throws IOException
	{
		String headSha = branchHead(s);
		Reply headCommit = require(call(s, "GET", url(s, "git/commits/" + headSha), null), 200, "read head commit");
		String baseTree = headCommit.json.getAsJsonObject("tree").get("sha").getAsString();

		String tree = baseTree;
		List<JsonObject> chunk = new ArrayList<>();
		int chunkBytes = 0;
		for (Map.Entry<String, String> e : files.entrySet())
		{
			JsonObject entry = new JsonObject();
			entry.addProperty("path", e.getKey());
			entry.addProperty("mode", "100644");
			entry.addProperty("type", "blob");
			entry.addProperty("content", e.getValue());
			chunk.add(entry);
			chunkBytes += e.getValue().length();
			if (chunkBytes >= CHUNK_BYTES || chunk.size() >= CHUNK_FILES)
			{
				tree = createTree(s, tree, chunk);
				chunk.clear();
				chunkBytes = 0;
			}
		}
		if (!chunk.isEmpty())
		{
			tree = createTree(s, tree, chunk);
		}
		if (tree.equals(baseTree))
		{
			return Result.ok("Already up to date on " + s.repo + "@" + s.branch);
		}

		JsonObject commit = new JsonObject();
		commit.addProperty("message", message);
		commit.addProperty("tree", tree);
		JsonArray parents = new JsonArray();
		parents.add(headSha);
		commit.add("parents", parents);
		if (!s.authorName.isEmpty() && !s.authorEmail.isEmpty())
		{
			JsonObject who = new JsonObject();
			who.addProperty("name", s.authorName);
			who.addProperty("email", s.authorEmail);
			who.addProperty("date", Instant.now().toString());
			commit.add("author", who);
			commit.add("committer", who);
		}
		Reply created = require(call(s, "POST", url(s, "git/commits"), commit), 201, "create commit");
		String commitSha = created.json.get("sha").getAsString();

		JsonObject update = new JsonObject();
		update.addProperty("sha", commitSha);
		update.addProperty("force", false);
		require(call(s, "PATCH", refUpdateUrl(s, s.branch), update), 200, "update branch");

		return new Result(true, "Pushed " + files.size() + " file(s) to " + s.repo + "@" + s.branch
			+ " (" + shortSha(commitSha) + ")", commitSha, files.size());
	}

	private String createTree(Settings s, String baseTree, List<JsonObject> entries) throws IOException
	{
		JsonObject body = new JsonObject();
		body.addProperty("base_tree", baseTree);
		JsonArray arr = new JsonArray();
		for (JsonObject e : entries)
		{
			arr.add(e);
		}
		body.add("tree", arr);
		Reply r = require(call(s, "POST", url(s, "git/trees"), body), 201, "create tree");
		return r.json.get("sha").getAsString();
	}

	/** Current head of the configured branch, creating the branch (or initialising an empty repo) if needed. */
	private String branchHead(Settings s) throws IOException
	{
		Reply r = call(s, "GET", refUrl(s, s.branch), null);
		if (r.code == 200)
		{
			return refSha(r);
		}
		if (r.code == 409)
		{
			bootstrapEmptyRepo(s);
			r = call(s, "GET", refUrl(s, s.branch), null);
			if (r.code == 200)
			{
				return refSha(r);
			}
		}
		if (r.code == 404)
		{
			return createBranchFromDefault(s);
		}
		throw new ApiException(r.code, explain(r));
	}

	private String createBranchFromDefault(Settings s) throws IOException
	{
		Reply repo = require(call(s, "GET", url(s, ""), null), 200, "read repository");
		String def = repo.json.get("default_branch").getAsString();
		if (def.equals(s.branch))
		{
			throw new ApiException(404, "Branch '" + s.branch + "' not found");
		}
		Reply defRef = call(s, "GET", refUrl(s, def), null);
		if (defRef.code == 409)
		{
			bootstrapEmptyRepo(s);
			defRef = call(s, "GET", refUrl(s, def), null);
		}
		String sha = refSha(require(defRef, 200, "read default branch"));
		JsonObject body = new JsonObject();
		body.addProperty("ref", "refs/heads/" + s.branch);
		body.addProperty("sha", sha);
		require(call(s, "POST", url(s, "git/refs"), body), 201, "create branch");
		return sha;
	}

	/** The Git Data API refuses to work on a repository with no commits; the Contents API can create the first one. */
	private void bootstrapEmptyRepo(Settings s) throws IOException
	{
		JsonObject body = new JsonObject();
		body.addProperty("message", "Initialise repository for RuneGit");
		String readme = "# RuneGit data\n\nWritten by the RuneGit RuneLite plugin.\n";
		body.addProperty("content", Base64.getEncoder().encodeToString(readme.getBytes(StandardCharsets.UTF_8)));
		Reply r = call(s, "PUT", url(s, "contents/README.md"), body);
		if (r.code != 201 && r.code != 200)
		{
			throw new ApiException(r.code, "Could not initialise the empty repository: " + explain(r));
		}
	}

	// ------------------------------------------------------------------ HTTP helpers

	private HttpUrl url(Settings s, String path)
	{
		HttpUrl base = HttpUrl.parse(s.apiBase);
		HttpUrl.Builder b = base.newBuilder().addPathSegments("repos/" + s.repo);
		if (!path.isEmpty())
		{
			b.addPathSegments(path);
		}
		return b.build();
	}

	/** URL for reading a branch ref: GitHub uses the singular /git/ref/ for GET. */
	private HttpUrl refUrl(Settings s, String branch)
	{
		return url(s, "git/ref/heads").newBuilder().addPathSegments(branch).build();
	}

	/** URL for moving a branch ref: GitHub uses the plural /git/refs/ for PATCH. */
	private HttpUrl refUpdateUrl(Settings s, String branch)
	{
		return url(s, "git/refs/heads").newBuilder().addPathSegments(branch).build();
	}

	private Reply call(Settings s, String method, HttpUrl url, JsonObject body) throws IOException
	{
		Request.Builder rb = new Request.Builder()
			.url(url)
			.header("Authorization", "Bearer " + s.token)
			.header("Accept", "application/vnd.github+json")
			.header("X-GitHub-Api-Version", "2022-11-28")
			.header("User-Agent", "RuneGit-RuneLite-Plugin");
		RequestBody rbody = body == null ? null : RequestBody.create(JSON, gson.toJson(body));
		switch (method)
		{
			case "GET":
				rb.get();
				break;
			case "POST":
				rb.post(rbody);
				break;
			case "PUT":
				rb.put(rbody);
				break;
			case "PATCH":
				rb.patch(rbody);
				break;
			default:
				throw new IllegalArgumentException(method);
		}
		try (Response resp = http.newCall(rb.build()).execute())
		{
			String raw = resp.body() == null ? "" : resp.body().string();
			JsonObject json = null;
			if (raw.startsWith("{"))
			{
				try
				{
					JsonElement el = gson.fromJson(raw, JsonElement.class);
					json = el.isJsonObject() ? el.getAsJsonObject() : null;
				}
				catch (RuntimeException ignored)
				{
					// leave json null; raw is used for messages
				}
			}
			return new Reply(resp.code(), json, raw);
		}
	}

	private Reply require(Reply r, int expected, String what) throws ApiException
	{
		if (r.code != expected || r.json == null)
		{
			throw new ApiException(r.code, "Could not " + what + ": " + explain(r));
		}
		return r;
	}

	private static String refSha(Reply r)
	{
		return r.json.getAsJsonObject("object").get("sha").getAsString();
	}

	private static String shortSha(String sha)
	{
		return sha.length() > 7 ? sha.substring(0, 7) : sha;
	}

	private static String explain(Reply r)
	{
		switch (r.code)
		{
			case 401:
				return "GitHub rejected the token (401): " + r.message();
			case 403:
				return "Access denied or rate limited (403): " + r.message();
			case 404:
				return "Not found (404): repository, branch or token access is wrong. " + r.message();
			case 409:
				return "Conflict (409): " + r.message();
			case 422:
				return "Rejected (422): " + r.message();
			default:
				return "HTTP " + r.code + ": " + r.message();
		}
	}

	private static String describe(IOException ex)
	{
		if (ex instanceof ApiException)
		{
			return ex.getMessage();
		}
		return "Network error: " + ex.getClass().getSimpleName() + (ex.getMessage() == null ? "" : " - " + ex.getMessage());
	}
}
