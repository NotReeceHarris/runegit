package com.runegit.data;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Computes git blob ids, so we can tell whether a local file already matches what we pushed. */
public final class GitSha
{
	private GitSha()
	{
	}

	/** Equivalent of {@code git hash-object} for a blob: sha1("blob &lt;len&gt;\0" + content). */
	public static String blob(byte[] content)
	{
		try
		{
			MessageDigest md = MessageDigest.getInstance("SHA-1");
			md.update(("blob " + content.length + "\0").getBytes(StandardCharsets.US_ASCII));
			md.update(content);
			byte[] digest = md.digest();
			StringBuilder sb = new StringBuilder(40);
			for (byte b : digest)
			{
				sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
			}
			return sb.toString();
		}
		catch (NoSuchAlgorithmException e)
		{
			throw new IllegalStateException(e);
		}
	}

	public static String blob(String utf8)
	{
		return blob(utf8.getBytes(StandardCharsets.UTF_8));
	}
}
