package com.runegit;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;
import net.runelite.client.config.Range;
import net.runelite.client.config.Units;

@ConfigGroup(RuneGitConfig.GROUP)
public interface RuneGitConfig extends Config
{
	String GROUP = "runegit";

	@ConfigSection(
		name = "Git repository",
		description = "Where the JSON data is pushed. Use the RuneGit side panel to test the connection or sync now.",
		position = 0
	)
	String repoSection = "repo";

	@ConfigSection(
		name = "Tracking",
		description = "What gets recorded.",
		position = 1
	)
	String trackingSection = "tracking";

	@ConfigSection(
		name = "Flipping",
		description = "How GE flips are valued.",
		position = 2
	)
	String flippingSection = "flipping";

	// ------------------------------------------------------------------ repository

	@ConfigItem(
		keyName = "syncEnabled",
		name = "Push to git",
		description = "Commit the recorded JSON to the repository below. When off, data is only written locally.",
		warning = "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers",
		section = repoSection,
		position = 0
	)
	default boolean syncEnabled()
	{
		return false;
	}

	@ConfigItem(
		keyName = "repository",
		name = "Repository",
		description = "GitHub repository as owner/name, e.g. yourname/osrs-data. Use a PRIVATE repository: the data includes your position and wealth.",
		section = repoSection,
		position = 1
	)
	default String repository()
	{
		return "";
	}

	@ConfigItem(
		keyName = "branch",
		name = "Branch",
		description = "Branch to commit to. Created from the default branch if it does not exist.",
		section = repoSection,
		position = 2
	)
	default String branch()
	{
		return "main";
	}

	@ConfigItem(
		keyName = "token",
		name = "Access token",
		description = "GitHub personal access token. A fine-grained token limited to this one repository with 'Contents: Read and write' is enough. "
			+ "Leave empty to use the RUNEGIT_TOKEN environment variable instead, which keeps the token out of your RuneLite profile.",
		secret = true,
		section = repoSection,
		position = 3
	)
	default String token()
	{
		return "";
	}

	@ConfigItem(
		keyName = "repoFolder",
		name = "Folder in repo",
		description = "Optional sub-folder inside the repository to write into (e.g. osrs). Empty = repository root. Each account gets its own folder below this.",
		section = repoSection,
		position = 4
	)
	default String repoFolder()
	{
		return "";
	}

	@Range(min = 1, max = 240)
	@Units(Units.MINUTES)
	@ConfigItem(
		keyName = "syncIntervalMinutes",
		name = "Push every",
		description = "How often to push changes. Nothing is pushed if nothing changed. A push is also attempted on logout.",
		section = repoSection,
		position = 5
	)
	default int syncIntervalMinutes()
	{
		return 10;
	}

	@ConfigItem(
		keyName = "authorName",
		name = "Commit author name",
		description = "Optional. Leave empty to use the identity of the token's owner.",
		section = repoSection,
		position = 6
	)
	default String authorName()
	{
		return "";
	}

	@ConfigItem(
		keyName = "authorEmail",
		name = "Commit author email",
		description = "Optional, used together with the author name.",
		section = repoSection,
		position = 7
	)
	default String authorEmail()
	{
		return "";
	}

	@ConfigItem(
		keyName = "apiBaseUrl",
		name = "API base URL",
		description = "Only change for GitHub Enterprise Server (e.g. https://git.example.com/api/v3). Must be https.",
		section = repoSection,
		position = 8
	)
	default String apiBaseUrl()
	{
		return "https://api.github.com";
	}

	// ------------------------------------------------------------------ tracking

	@ConfigItem(
		keyName = "trackGe",
		name = "Grand Exchange & flips",
		description = "Record every GE fill, offer events, and FIFO-matched flip profit.",
		section = trackingSection,
		position = 0
	)
	default boolean trackGe()
	{
		return true;
	}

	@ConfigItem(
		keyName = "trackXp",
		name = "XP & levels",
		description = "Record XP gained per skill, level-ups.",
		section = trackingSection,
		position = 1
	)
	default boolean trackXp()
	{
		return true;
	}

	@ConfigItem(
		keyName = "trackLoot",
		name = "Kills & loot",
		description = "Record kills and drops. Uses RuneLite's Loot Tracker plugin as the source, so that plugin must be enabled.",
		section = trackingSection,
		position = 2
	)
	default boolean trackLoot()
	{
		return true;
	}

	@ConfigItem(
		keyName = "trackSteps",
		name = "Steps & play time",
		description = "Count steps (tiles walked or run) and time logged in.",
		section = trackingSection,
		position = 3
	)
	default boolean trackSteps()
	{
		return true;
	}

	@ConfigItem(
		keyName = "trackPosition",
		name = "Position trail",
		description = "Record your position at the interval below (only when it changed).",
		section = trackingSection,
		position = 4
	)
	default boolean trackPosition()
	{
		return true;
	}

	@Range(min = 10, max = 600)
	@Units(Units.SECONDS)
	@ConfigItem(
		keyName = "positionIntervalSeconds",
		name = "Position interval",
		description = "How often to sample your position for the trail.",
		section = trackingSection,
		position = 5
	)
	default int positionIntervalSeconds()
	{
		return 60;
	}

	@ConfigItem(
		keyName = "trackEvents",
		name = "Deaths, pets, drops & KC",
		description = "Record deaths, pets, collection log slots, quest/clue completions and boss kill counts from chat messages.",
		section = trackingSection,
		position = 6
	)
	default boolean trackEvents()
	{
		return true;
	}

	@ConfigItem(
		keyName = "trackBank",
		name = "Bank contents",
		description = "Save your bank (bank.json) whenever you open it, and include its value in net worth.",
		section = trackingSection,
		position = 7
	)
	default boolean trackBank()
	{
		return true;
	}

	@ConfigItem(
		keyName = "trackQuests",
		name = "Quest states",
		description = "Save quest completion states (quests.json).",
		section = trackingSection,
		position = 8
	)
	default boolean trackQuests()
	{
		return true;
	}

	@Range(min = 1, max = 60)
	@Units(Units.MINUTES)
	@ConfigItem(
		keyName = "snapshotIntervalMinutes",
		name = "Snapshot every",
		description = "How often to refresh snapshot.json (levels, vitals, gear, inventory, GE slots) and sample net worth.",
		section = trackingSection,
		position = 9
	)
	default int snapshotIntervalMinutes()
	{
		return 5;
	}

	@ConfigItem(
		keyName = "dayBoundary",
		name = "Day boundary",
		description = "Which midnight splits the daily files. UTC matches the game's daily reset.",
		section = trackingSection,
		position = 10
	)
	default DayBoundary dayBoundary()
	{
		return DayBoundary.LOCAL;
	}

	// ------------------------------------------------------------------ flipping

	@ConfigItem(
		keyName = "estimateTax",
		name = "Deduct GE tax",
		description = "Estimate the GE tax on every sale and subtract it from flip profit. Turn off if you find the totals the game reports for sells already include tax.",
		section = flippingSection,
		position = 0
	)
	default boolean estimateTax()
	{
		return true;
	}

	@Range(min = 0, max = 20)
	@Units(Units.PERCENT)
	@ConfigItem(
		keyName = "taxPercent",
		name = "GE tax rate",
		description = "Tax rate in percent, rounded down per item and capped at 5M per item. Items sold for under 50 gp each, and the wiki's list of exempt items, are not taxed.",
		section = flippingSection,
		position = 1
	)
	default int taxPercent()
	{
		return 2;
	}

	enum DayBoundary
	{
		LOCAL("Local time"),
		UTC("UTC (game reset)");

		private final String label;

		DayBoundary(String label)
		{
			this.label = label;
		}

		@Override
		public String toString()
		{
			return label;
		}
	}
}
