package com.runegit;

import java.io.File;
import net.runelite.client.util.Filepath;

public final class TestSupport
{
	private TestSupport()
	{
	}

	public static Filepath root(File dir)
	{
		return Filepath.Unchecked.getRooted(dir.toPath());
	}
}
