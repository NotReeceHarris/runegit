package com.runegit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import org.junit.Test;

/** Catches the kind of config mistakes that otherwise only show up as a broken settings page at runtime. */
public class RuneGitConfigTest
{
	@Test
	public void groupNameIsSpecific()
	{
		ConfigGroup g = RuneGitConfig.class.getAnnotation(ConfigGroup.class);
		assertNotNull(g);
		assertEquals("runegit", g.value());
		assertEquals(RuneGitConfig.GROUP, g.value());
	}

	@Test
	public void keysAreUniqueAndSectionsExist() throws Exception
	{
		Set<String> sections = new HashSet<>();
		for (Field f : RuneGitConfig.class.getDeclaredFields())
		{
			if (f.isAnnotationPresent(ConfigSection.class))
			{
				sections.add((String) f.get(null));
			}
		}
		assertEquals(3, sections.size());

		Set<String> keys = new HashSet<>();
		Set<String> names = new HashSet<>();
		for (Method m : RuneGitConfig.class.getDeclaredMethods())
		{
			ConfigItem item = m.getAnnotation(ConfigItem.class);
			if (item == null)
			{
				continue;
			}
			assertTrue("duplicate key " + item.keyName(), keys.add(item.keyName()));
			assertTrue("duplicate name " + item.name(), names.add(item.name()));
			assertEquals("method name should match key: " + item.keyName(), m.getName(), item.keyName());
			assertTrue("unknown section " + item.section() + " on " + item.keyName(), sections.contains(item.section()));
			assertFalse("description needed on " + item.keyName(), item.description().isEmpty());
		}
		assertTrue(keys.size() >= 20);
	}

	@Test
	public void pushingToGitIsOptInWithTheRequiredWarning() throws Exception
	{
		Method m = RuneGitConfig.class.getMethod("syncEnabled");
		ConfigItem item = m.getAnnotation(ConfigItem.class);
		assertEquals("This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers",
			item.warning());
		RuneGitConfig defaults = new RuneGitConfig()
		{
		};
		assertFalse("must be disabled by default", defaults.syncEnabled());
	}

	@Test
	public void tokenFieldIsMaskedAndEmptyByDefault() throws Exception
	{
		ConfigItem item = RuneGitConfig.class.getMethod("token").getAnnotation(ConfigItem.class);
		assertTrue(item.secret());
		RuneGitConfig defaults = new RuneGitConfig()
		{
		};
		assertEquals("", defaults.token());
		assertEquals("main", defaults.branch());
		assertEquals("https://api.github.com", defaults.apiBaseUrl());
		assertEquals(2, defaults.taxPercent());
		assertTrue(defaults.trackGe() && defaults.trackXp() && defaults.trackLoot() && defaults.trackSteps());
	}
}
