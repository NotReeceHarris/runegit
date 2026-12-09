package com.runegit.data;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.util.Filepath;

/**
 * A small JSON file store rooted at one directory. All disk access goes through RuneLite's {@link Filepath}.
 * <p>
 * Writes are atomic (temp file + move) and skipped when the content is unchanged. The store remembers the git blob
 * sha of every file it has seen, which the sync layer uses to decide what still needs pushing.
 * <p>
 * Paths given to this class are always forward-slash relative paths like {@code reece/days/2026-12-09.json}.
 */
@Slf4j
public class DataStore
{
	private final Filepath root;
	private final Gson gson;
	private final Map<String, String> shaByPath = new HashMap<>();

	public DataStore(Filepath root, Gson gson)
	{
		this.root = root;
		this.gson = gson.newBuilder().setPrettyPrinting().disableHtmlEscaping().create();
	}

	public Filepath getRoot()
	{
		return root;
	}

	private Filepath resolve(String rel)
	{
		String[] parts = rel.split("/");
		for (String p : parts)
		{
			if (p.isEmpty() || p.equals(".") || p.equals(".."))
			{
				throw new IllegalArgumentException("bad path: " + rel);
			}
		}
		String[] rest = new String[parts.length - 1];
		System.arraycopy(parts, 1, rest, 0, rest.length);
		return root.join(parts[0], rest);
	}

	/** Reads and parses a JSON file. Returns null if missing. A corrupt file is moved aside and null is returned. */
	public synchronized <T> T read(String rel, Class<T> type)
	{
		String text = readText(rel);
		if (text == null)
		{
			return null;
		}
		try
		{
			T value = gson.fromJson(text, type);
			if (value != null)
			{
				return value;
			}
		}
		catch (JsonParseException ex)
		{
			log.warn("Could not parse {}: {}", rel, ex.getMessage());
		}
		backupCorrupt(rel);
		return null;
	}

	private void backupCorrupt(String rel)
	{
		try
		{
			Filepath src = resolve(rel);
			Filepath dst = resolve(rel + ".corrupt-" + System.currentTimeMillis());
			src.moveTo(dst, StandardCopyOption.REPLACE_EXISTING);
			shaByPath.remove(rel);
			log.warn("Moved unreadable file {} aside", rel);
		}
		catch (IOException | RuntimeException ex)
		{
			log.warn("Could not move corrupt file {} aside", rel, ex);
		}
	}

	/** Returns the file's text, or null if it does not exist or cannot be read. */
	public synchronized String readText(String rel)
	{
		try
		{
			Filepath file = resolve(rel);
			if (!file.isFile())
			{
				return null;
			}
			try (InputStream in = file.openInputStream())
			{
				return new String(in.readAllBytes(), StandardCharsets.UTF_8);
			}
		}
		catch (IOException | RuntimeException ex)
		{
			log.warn("Could not read {}", rel, ex);
			return null;
		}
	}

	/** Serialises the object and writes it if the content changed. Returns true if the file changed. */
	public synchronized boolean writeJson(String rel, Object value)
	{
		return writeText(rel, gson.toJson(value) + "\n");
	}

	/** Writes the text if it differs from what we last wrote or saw. Returns true if the file changed. */
	public synchronized boolean writeText(String rel, String text)
	{
		byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
		String sha = GitSha.blob(bytes);
		if (sha.equals(shaByPath.get(rel)))
		{
			return false;
		}
		try
		{
			Filepath target = resolve(rel);
			Filepath parent = target.getParent();
			if (parent != null)
			{
				parent.createDirectories();
			}
			Filepath tmp = resolve(rel + ".tmp");
			tmp.write(bytes);
			tmp.moveTo(target, StandardCopyOption.REPLACE_EXISTING);
			shaByPath.put(rel, sha);
			return true;
		}
		catch (IOException | RuntimeException ex)
		{
			log.warn("Could not write {}", rel, ex);
			return false;
		}
	}

	/** Hashes every file already on disk, so that {@link #shas()} covers data from earlier sessions. */
	public synchronized void scan()
	{
		try
		{
			if (!root.isDirectory())
			{
				return;
			}
			String prefix = root.toString().replace('\\', '/');
			if (!prefix.endsWith("/"))
			{
				prefix += "/";
			}
			List<Filepath> files;
			try (Stream<Filepath> walk = root.walk())
			{
				files = walk.filter(Filepath::isFile).collect(Collectors.toList());
			}
			for (Filepath file : files)
			{
				String full = file.toString().replace('\\', '/');
				if (!full.startsWith(prefix))
				{
					continue;
				}
				String rel = full.substring(prefix.length());
				if (!isSyncable(rel) || shaByPath.containsKey(rel))
				{
					continue;
				}
				try (InputStream in = file.openInputStream())
				{
					shaByPath.put(rel, GitSha.blob(in.readAllBytes()));
				}
			}
		}
		catch (IOException | RuntimeException ex)
		{
			log.warn("Could not scan data directory", ex);
		}
	}

	/** Temp and quarantined files never leave the machine. */
	static boolean isSyncable(String rel)
	{
		return rel.endsWith(".json");
	}

	/** Snapshot of relative path -> git blob sha for every known file. */
	public synchronized Map<String, String> shas()
	{
		Map<String, String> copy = new HashMap<>();
		for (Map.Entry<String, String> e : shaByPath.entrySet())
		{
			if (isSyncable(e.getKey()))
			{
				copy.put(e.getKey(), e.getValue());
			}
		}
		return copy;
	}

	public synchronized List<String> paths()
	{
		return new ArrayList<>(shas().keySet());
	}
}
