package com.runegit.sync;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.runegit.data.GitSha;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Just enough of the GitHub REST Git Data API to exercise {@link GitHubClient}: refs, commits, trees (with inline
 * content) and the contents endpoint used to initialise an empty repository. It is strict where GitHub is strict, in
 * particular a ref update that is not a fast-forward is rejected with 422.
 */
class MockGitHub implements AutoCloseable
{
	static class Req
	{
		final String method;
		final String path;
		final String auth;
		final String body;

		Req(String method, String path, String auth, String body)
		{
			this.method = method;
			this.path = path;
			this.auth = auth;
			this.body = body;
		}
	}

	static class Commit
	{
		String sha;
		String tree;
		List<String> parents = new ArrayList<>();
		String message;
		JsonObject raw;
	}

	private final Gson gson = new Gson();
	private final HttpServer server;
	final String baseUrl;
	final String repoPath = "/repos/me/data";

	String validToken = "secret-token";
	boolean repoExists = true;
	boolean isPrivate = true;
	boolean canPush = true;
	boolean empty;
	String defaultBranch = "main";
	/** Number of upcoming ref updates to answer with 422 after sneaking a competing commit onto the branch. */
	int raceOnNextRefUpdates;

	final Map<String, String> refs = new LinkedHashMap<>();
	final Map<String, Commit> commits = new LinkedHashMap<>();
	final Map<String, Map<String, String>> trees = new LinkedHashMap<>();
	final List<Req> requests = new ArrayList<>();
	/** The paths contained in each POST /git/trees request, in order. */
	final List<List<String>> treeRequests = new ArrayList<>();
	private int counter;

	MockGitHub() throws IOException
	{
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", this::handle);
		server.start();
		baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
	}

	@Override
	public void close()
	{
		server.stop(0);
	}

	GitHubClient.Settings settings(String branch)
	{
		return new GitHubClient.Settings(baseUrl, "me/data", branch, validToken, "", "");
	}

	// ------------------------------------------------------------------ state helpers

	private String nextSha()
	{
		return String.format("%040x", ++counter);
	}

	/** Creates a commit on a branch containing exactly the given files (parent = current head, if any). */
	String seed(String branch, Map<String, String> files)
	{
		String parent = refs.get(branch);
		Map<String, String> tree = new TreeMap<>(parent == null ? new TreeMap<>() : treeOf(parent));
		tree.putAll(files);
		String treeSha = storeTree(tree);
		Commit c = new Commit();
		c.sha = nextSha();
		c.tree = treeSha;
		if (parent != null)
		{
			c.parents.add(parent);
		}
		c.message = "seed";
		commits.put(c.sha, c);
		refs.put(branch, c.sha);
		empty = false;
		return c.sha;
	}

	private String storeTree(Map<String, String> files)
	{
		String sha = "tree" + GitSha.blob(new TreeMap<>(files).toString());
		trees.put(sha, new TreeMap<>(files));
		return sha;
	}

	Map<String, String> treeOf(String commitSha)
	{
		return trees.get(commits.get(commitSha).tree);
	}

	Map<String, String> headFiles(String branch)
	{
		return treeOf(refs.get(branch));
	}

	Commit head(String branch)
	{
		return commits.get(refs.get(branch));
	}

	long count(String method, String pathSuffix)
	{
		return requests.stream().filter(r -> r.method.equals(method) && r.path.endsWith(pathSuffix)).count();
	}

	// ------------------------------------------------------------------ HTTP

	private void handle(HttpExchange ex) throws IOException
	{
		String method = ex.getRequestMethod();
		String path = ex.getRequestURI().getPath();
		String body = read(ex.getRequestBody());
		String auth = ex.getRequestHeaders().getFirst("Authorization");
		synchronized (this)
		{
			requests.add(new Req(method, path, auth, body));
			try
			{
				route(ex, method, path, body, auth);
			}
			catch (RuntimeException e)
			{
				e.printStackTrace();
				reply(ex, 500, msg("mock server error: " + e));
			}
		}
	}

	private void route(HttpExchange ex, String method, String path, String body, String auth) throws IOException
	{
		if (!("Bearer " + validToken).equals(auth))
		{
			reply(ex, 401, msg("Bad credentials"));
			return;
		}
		if (!path.startsWith(repoPath) || !repoExists)
		{
			reply(ex, 404, msg("Not Found"));
			return;
		}
		String rest = path.substring(repoPath.length());
		JsonObject in = body.isEmpty() ? new JsonObject() : gson.fromJson(body, JsonObject.class);

		if (method.equals("GET") && rest.isEmpty())
		{
			JsonObject o = new JsonObject();
			o.addProperty("private", isPrivate);
			o.addProperty("default_branch", defaultBranch);
			JsonObject perms = new JsonObject();
			perms.addProperty("push", canPush);
			o.add("permissions", perms);
			reply(ex, 200, o.toString());
		}
		else if (method.equals("GET") && rest.startsWith("/git/ref/heads/"))
		{
			String branch = rest.substring("/git/ref/heads/".length());
			if (empty)
			{
				reply(ex, 409, msg("Git Repository is empty."));
			}
			else if (!refs.containsKey(branch))
			{
				reply(ex, 404, msg("Not Found"));
			}
			else
			{
				JsonObject obj = new JsonObject();
				obj.addProperty("sha", refs.get(branch));
				JsonObject o = new JsonObject();
				o.add("object", obj);
				reply(ex, 200, o.toString());
			}
		}
		else if (method.equals("GET") && rest.startsWith("/git/commits/"))
		{
			Commit c = commits.get(rest.substring("/git/commits/".length()));
			if (c == null)
			{
				reply(ex, 404, msg("Not Found"));
				return;
			}
			JsonObject t = new JsonObject();
			t.addProperty("sha", c.tree);
			JsonObject o = new JsonObject();
			o.addProperty("sha", c.sha);
			o.add("tree", t);
			reply(ex, 200, o.toString());
		}
		else if (method.equals("POST") && rest.equals("/git/trees"))
		{
			Map<String, String> files = new TreeMap<>(trees.get(in.get("base_tree").getAsString()));
			List<String> paths = new ArrayList<>();
			for (JsonElement el : in.getAsJsonArray("tree"))
			{
				JsonObject e = el.getAsJsonObject();
				if (!e.has("content"))
				{
					reply(ex, 422, msg("mock only supports inline content"));
					return;
				}
				files.put(e.get("path").getAsString(), e.get("content").getAsString());
				paths.add(e.get("path").getAsString());
			}
			treeRequests.add(paths);
			JsonObject o = new JsonObject();
			o.addProperty("sha", storeTree(files));
			reply(ex, 201, o.toString());
		}
		else if (method.equals("POST") && rest.equals("/git/commits"))
		{
			Commit c = new Commit();
			c.sha = nextSha();
			c.tree = in.get("tree").getAsString();
			for (JsonElement p : in.getAsJsonArray("parents"))
			{
				c.parents.add(p.getAsString());
			}
			c.message = in.get("message").getAsString();
			c.raw = in;
			commits.put(c.sha, c);
			JsonObject o = new JsonObject();
			o.addProperty("sha", c.sha);
			reply(ex, 201, o.toString());
		}
		else if (method.equals("PATCH") && rest.startsWith("/git/refs/heads/"))
		{
			String branch = rest.substring("/git/refs/heads/".length());
			String sha = in.get("sha").getAsString();
			if (raceOnNextRefUpdates > 0)
			{
				raceOnNextRefUpdates--;
				Map<String, String> other = new TreeMap<>();
				other.put("someone-else.txt", "pushed meanwhile " + counter);
				seed(branch, other);
				reply(ex, 422, msg("Update is not a fast forward"));
				return;
			}
			Commit c = commits.get(sha);
			if (c == null || c.parents.isEmpty() || !c.parents.get(0).equals(refs.get(branch)))
			{
				reply(ex, 422, msg("Update is not a fast forward"));
				return;
			}
			refs.put(branch, sha);
			JsonObject obj = new JsonObject();
			obj.addProperty("sha", sha);
			JsonObject o = new JsonObject();
			o.add("object", obj);
			reply(ex, 200, o.toString());
		}
		else if (method.equals("POST") && rest.equals("/git/refs"))
		{
			String ref = in.get("ref").getAsString();
			refs.put(ref.substring("refs/heads/".length()), in.get("sha").getAsString());
			reply(ex, 201, "{}");
		}
		else if (method.equals("PUT") && rest.equals("/contents/README.md"))
		{
			if (!empty)
			{
				reply(ex, 422, msg("\"sha\" wasn't supplied."));
				return;
			}
			Map<String, String> f = new TreeMap<>();
			f.put("README.md", "readme");
			seed(defaultBranch, f);
			reply(ex, 201, "{}");
		}
		else
		{
			reply(ex, 404, msg("no mock route for " + method + " " + rest));
		}
	}

	private String msg(String m)
	{
		JsonObject o = new JsonObject();
		o.addProperty("message", m);
		return o.toString();
	}

	private static void reply(HttpExchange ex, int code, String json) throws IOException
	{
		byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
		ex.getResponseHeaders().add("Content-Type", "application/json");
		ex.sendResponseHeaders(code, bytes.length);
		ex.getResponseBody().write(bytes);
		ex.close();
	}

	private static String read(InputStream in) throws IOException
	{
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] buf = new byte[4096];
		int n;
		while ((n = in.read(buf)) > 0)
		{
			out.write(buf, 0, n);
		}
		return new String(out.toByteArray(), StandardCharsets.UTF_8);
	}
}
