package com.runegit;

import com.google.gson.Gson;
import com.google.inject.Provides;
import com.runegit.data.AccountSession;
import com.runegit.data.DataStore;
import com.runegit.data.Models.GameEvent;
import com.runegit.data.Models.LootItem;
import com.runegit.data.Models.LootRecord;
import com.runegit.data.Models.Pos;
import com.runegit.data.Models.PosSample;
import com.runegit.data.Models.WealthSample;
import com.runegit.ge.GeTracker;
import com.runegit.sync.GitHubClient;
import com.runegit.sync.SyncManager;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.ChatMessage;
import net.runelite.client.events.ConfigChanged;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GrandExchangeOfferChanged;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.StatChanged;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.util.Filepath;
import net.runelite.client.util.Text;
import okhttp3.OkHttpClient;

@Slf4j
@PluginDescriptor(
	name = "RuneGit",
	description = "Track GE flips, XP, kills, steps and stats as JSON and commit them to a git repository",
	tags = {"flipping", "grand exchange", "profit", "tracker", "git", "json", "export"},
	internalName = "runegit"
)
public class RuneGitPlugin extends Plugin implements RuneGitPanel.Actions
{
	private static final String TOKEN_ENV = "RUNEGIT_TOKEN";
	/** GE offers are re-sent by the game for a few ticks after login / hop; anything found then is "replayed". */
	private static final int REPLAY_TICKS = 5;
	/** Wait this many ticks after login before the first snapshot, so varps and quests have loaded. */
	private static final int SNAPSHOT_WARMUP_TICKS = 10;
	private static final int MAX_PENDING_OFFERS = 32;

	private static final Pattern KILL_COUNT = Pattern.compile(
		"^Your (.+?) (?:kill|harvest|lap|completion|success|chest) count is: ([\\d,]+)\\.?$");
	private static final Pattern COLLECTION_LOG = Pattern.compile("^New item added to your collection log: (.+)$");
	private static final Pattern QUEST = Pattern.compile("^Congratulations, you've completed a quest: (.+)$");
	private static final Pattern CLUE = Pattern.compile(
		"^You have completed (\\d+) (beginner|easy|medium|hard|elite|master) Treasure Trails?\\.?$", Pattern.CASE_INSENSITIVE);
	private static final Pattern PET = Pattern.compile(
		"You have a funny feeling like you('re| would have)? (being )?followed|You feel something weird sneaking into your backpack");
	private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

	@Inject
	private Client client;
	@Inject
	private ClientThread clientThread;
	@Inject
	private ClientToolbar clientToolbar;
	@Inject
	private ItemManager itemManager;
	@Inject
	private RuneGitConfig config;
	@Inject
	private ScheduledExecutorService executor;
	@Inject
	private Gson gson;
	@Inject
	private OkHttpClient okHttpClient;
	@Inject
	private SnapshotBuilder snapshotBuilder;

	// Created in startUp, used from the background executor.
	private DataStore store;
	private SyncManager syncManager;
	private GitHubClient github;
	private RuneGitPanel panel;
	private NavigationButton navButton;
	private ScheduledFuture<?> loop;
	private volatile long lastSyncAttemptMs;

	// Client-thread state.
	private volatile AccountSession session;
	private GeTracker geTracker;
	private boolean initializing;
	private long initRetryAtMs;
	private final MovementTracker movement = new MovementTracker();
	private final Map<Skill, Integer> lastXp = new EnumMap<>(Skill.class);
	private final Map<Skill, Integer> lastLevel = new EnumMap<>(Skill.class);
	private final List<GeTracker.OfferView> pendingOffers = new ArrayList<>();
	private int loginTicks;
	private long nextSnapshotMs;
	private long nextPositionMs;
	private Pos lastTrailPos;
	private volatile Map<String, Object> lastSnapshot;

	@Provides
	RuneGitConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(RuneGitConfig.class);
	}

	// ====================================================================== lifecycle

	@Override
	protected void startUp() throws Exception
	{
		Filepath dir = getPluginDirectory();
		Filepath dataDir = dir.join("data");
		dataDir.createDirectories();
		store = new DataStore(dataDir, gson);
		DataStore stateStore = new DataStore(dir, gson);
		github = new GitHubClient(okHttpClient, gson);
		syncManager = new SyncManager(store, stateStore, github);

		panel = new RuneGitPanel(this, dataDir.toString());
		navButton = NavigationButton.builder()
			.tooltip("RuneGit")
			.icon(RuneGitPanel.icon())
			.priority(8)
			.panel(panel)
			.build();
		clientToolbar.addNavigation(navButton);

		executor.execute(store::scan);
		loop = executor.scheduleWithFixedDelay(this::backgroundLoop, 15, 15, TimeUnit.SECONDS);
		refreshStatus();

		// If the plugin is switched on while already logged in.
		clientThread.invokeLater(this::tryInitAccount);
	}

	@Override
	protected void shutDown()
	{
		clientToolbar.removeNavigation(navButton);
		if (loop != null)
		{
			loop.cancel(false);
			loop = null;
		}
		AccountSession s = session;
		clearClientState();
		executor.execute(() -> finish(s));
		panel = null;
		navButton = null;
	}

	private void clearClientState()
	{
		session = null;
		geTracker = null;
		initializing = false;
		lastXp.clear();
		lastLevel.clear();
		pendingOffers.clear();
		movement.reset();
		lastTrailPos = null;
		nextSnapshotMs = 0;
		nextPositionMs = 0;
	}

	/** Background: mark the session ended, write everything, and push once if enabled. */
	private void finish(AccountSession s)
	{
		Instant now = Instant.now();
		if (s != null)
		{
			s.endSession(now);
			Map<String, Object> snap = lastSnapshot;
			if (snap != null)
			{
				Map<String, Object> out = new LinkedHashMap<>(snap);
				out.put("loggedIn", false);
				out.put("loggedOutAt", now.toString());
				s.writeAux("snapshot.json", out);
			}
			s.flush(now);
		}
		if (config.syncEnabled())
		{
			doSync(false);
		}
	}

	// ====================================================================== background loop

	private void backgroundLoop()
	{
		try
		{
			Instant now = Instant.now();
			AccountSession s = session;
			if (s != null)
			{
				s.touch(now);
				s.flush(now);
			}
			if (config.syncEnabled())
			{
				long intervalMs = Math.max(1, config.syncIntervalMinutes()) * 60_000L;
				if (System.currentTimeMillis() - lastSyncAttemptMs >= intervalMs)
				{
					doSync(false);
				}
			}
			refreshStatus();
		}
		catch (RuntimeException ex)
		{
			log.warn("Background task failed", ex);
		}
	}

	private GitHubClient.Settings settings()
	{
		String token = config.token();
		if (token == null || token.trim().isEmpty())
		{
			String env = System.getenv(TOKEN_ENV);
			token = env == null ? "" : env;
		}
		return new GitHubClient.Settings(config.apiBaseUrl(), config.repository(), config.branch(), token,
			config.authorName(), config.authorEmail());
	}

	private synchronized void doSync(boolean manual)
	{
		lastSyncAttemptMs = System.currentTimeMillis();
		RuneGitPanel p = panel;
		if (p != null)
		{
			p.setBusy(true);
		}
		try
		{
			AccountSession s = session;
			if (s != null)
			{
				s.flush(Instant.now());
			}
			GitHubClient.Result r = syncManager.sync(settings(), config.repoFolder(), Instant.now());
			setStatusLine(r.ok ? "Last sync " + CLOCK.format(Instant.now()) + ": " + r.message : "Sync failed: " + r.message, !r.ok);
		}
		finally
		{
			if (p != null)
			{
				p.setBusy(false);
			}
		}
	}

	private void setStatusLine(String text, boolean error)
	{
		RuneGitPanel p = panel;
		if (p != null)
		{
			p.setStatus(text, error);
		}
	}

	/** Shows the sync state and today's numbers in the panel. */
	private void refreshStatus()
	{
		RuneGitPanel p = panel;
		if (p == null)
		{
			return;
		}
		AccountSession s = session;
		if (s != null)
		{
			p.setStats(s.summaryCopy(Instant.now()), s.totalsCopy().geProfit);
		}
		if (!config.syncEnabled())
		{
			p.setStatus("Git push is off. Data is saved locally only. Turn on 'Push to git' in the plugin settings.", false);
			return;
		}
		SyncManager.Status last = syncManager.getLastStatus();
		if (last == null)
		{
			String problem = settings().validate();
			p.setStatus(problem != null ? "Not configured: " + problem : "Waiting for the first push.", problem != null);
		}
	}

	// ====================================================================== panel actions

	@Override
	public void syncNow()
	{
		executor.execute(() ->
		{
			if (!config.syncEnabled())
			{
				setStatusLine("Turn on 'Push to git' in the plugin settings first.", true);
				return;
			}
			setStatusLine("Syncing...", false);
			doSync(true);
		});
	}

	@Override
	public void testConnection()
	{
		executor.execute(() ->
		{
			if (!config.syncEnabled())
			{
				setStatusLine("Turn on 'Push to git' in the plugin settings first.", true);
				return;
			}
			setStatusLine("Testing...", false);
			GitHubClient.Result r = github.testConnection(settings());
			setStatusLine(r.message, !r.ok);
		});
	}

	@Override
	public void forceResync()
	{
		executor.execute(() ->
		{
			syncManager.forgetUploaded();
			if (config.syncEnabled())
			{
				setStatusLine("Re-uploading everything...", false);
				doSync(true);
			}
			else
			{
				setStatusLine("Will re-upload everything on the next push.", false);
			}
		});
	}

	// ====================================================================== account / session

	private static String folderName(String playerName)
	{
		String s = playerName.replaceAll("[^A-Za-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
		return s.isEmpty() ? "player" : s;
	}

	private ZoneId zone()
	{
		return config.dayBoundary() == RuneGitConfig.DayBoundary.UTC ? ZoneOffset.UTC : ZoneId.systemDefault();
	}

	/** Client thread. Opens the account's data (on the background thread) once the player name is known. */
	private void tryInitAccount()
	{
		if (session != null || initializing || store == null || client.getGameState() != GameState.LOGGED_IN
			|| System.currentTimeMillis() < initRetryAtMs)
		{
			return;
		}
		Player p = client.getLocalPlayer();
		if (p == null || p.getName() == null)
		{
			return;
		}
		initializing = true;
		String account = folderName(p.getName());
		executor.execute(() ->
		{
			AccountSession s = null;
			try
			{
				s = new AccountSession(store, account, this::zone, Instant.now());
			}
			catch (RuntimeException ex)
			{
				log.warn("Could not open data for {}", account, ex);
			}
			AccountSession opened = s;
			clientThread.invokeLater(() -> onAccountOpened(opened, account));
		});
	}

	private void onAccountOpened(AccountSession s, String account)
	{
		initializing = false;
		if (s == null)
		{
			initRetryAtMs = System.currentTimeMillis() + 30_000;
			return;
		}
		if (client.getGameState() != GameState.LOGGED_IN || session != null || store == null)
		{
			return;
		}
		Instant now = Instant.now();
		session = s;
		geTracker = new GeTracker(s);
		s.beginSession(now, client.getWorld());
		nextSnapshotMs = 0;
		nextPositionMs = 0;
		RuneGitPanel p = panel;
		if (p != null)
		{
			p.setAccount(account);
		}
		for (GeTracker.OfferView o : pendingOffers)
		{
			applyOffer(o, true, now);
		}
		pendingOffers.clear();
	}

	private void endSession()
	{
		AccountSession s = session;
		clearClientState();
		RuneGitPanel p = panel;
		if (p != null)
		{
			p.setAccount(null);
		}
		if (s != null)
		{
			executor.execute(() -> finish(s));
		}
	}

	// ====================================================================== events

	@Subscribe
	public void onGameStateChanged(GameStateChanged e)
	{
		switch (e.getGameState())
		{
			case LOGGED_IN:
				loginTicks = 0;
				movement.reset();
				break;
			case LOGIN_SCREEN:
				endSession();
				break;
			default:
				break;
		}
	}

	@Subscribe
	public void onGameTick(GameTick tick)
	{
		loginTicks++;
		AccountSession s = session;
		if (s == null)
		{
			tryInitAccount();
			return;
		}
		Instant now = Instant.now();
		long nowMs = now.toEpochMilli();

		boolean wantPos = config.trackSteps() || config.trackPosition();
		Pos pos = wantPos ? snapshotBuilder.position() : null;
		if (config.trackSteps())
		{
			s.addPlayTick(now);
			if (pos != null)
			{
				MovementTracker.Result r = movement.onTick(pos.x, pos.y);
				if (r.steps > 0 || r.teleported)
				{
					s.addSteps(r.steps, r.teleported, now);
				}
			}
		}
		if (config.trackPosition() && pos != null && nowMs >= nextPositionMs)
		{
			nextPositionMs = nowMs + config.positionIntervalSeconds() * 1000L;
			if (lastTrailPos == null || lastTrailPos.x != pos.x || lastTrailPos.y != pos.y || lastTrailPos.plane != pos.plane)
			{
				lastTrailPos = pos;
				PosSample ps = new PosSample();
				ps.time = now.toString();
				ps.x = pos.x;
				ps.y = pos.y;
				ps.plane = pos.plane;
				ps.world = client.getWorld();
				s.addPosition(ps, now);
			}
		}
		if (loginTicks >= SNAPSHOT_WARMUP_TICKS && nowMs >= nextSnapshotMs)
		{
			nextSnapshotMs = nowMs + config.snapshotIntervalMinutes() * 60_000L;
			takeSnapshot(s, now);
		}
	}

	/** Client thread: read the game state, then hand the file writes to the background thread. */
	private void takeSnapshot(AccountSession s, Instant now)
	{
		Map<String, Object> snap = snapshotBuilder.snapshot(s.getAccount(), now);
		WealthSample wealth = snapshotBuilder.wealth(now);
		Map<String, Object> quests = config.trackQuests() ? snapshotBuilder.quests() : null;
		Map<String, Object> bank = config.trackBank() ? snapshotBuilder.takeBankFile() : null;
		lastSnapshot = snap;
		s.addWealth(wealth, now);
		executor.execute(() ->
		{
			s.writeAux("snapshot.json", snap);
			if (quests != null)
			{
				s.writeAux("quests.json", quests);
			}
			if (bank != null)
			{
				s.writeAux("bank.json", bank);
			}
		});
	}

	@Subscribe
	public void onGrandExchangeOfferChanged(GrandExchangeOfferChanged e)
	{
		if (!config.trackGe())
		{
			return;
		}
		GrandExchangeOffer o = e.getOffer();
		boolean empty = o.getState() == GrandExchangeOfferState.EMPTY || o.getItemId() <= 0;
		GeTracker.OfferView view = new GeTracker.OfferView(e.getSlot(), o.getItemId(),
			empty ? "" : snapshotBuilder.itemName(o.getItemId()), o.getTotalQuantity(), o.getQuantitySold(),
			o.getPrice(), o.getSpent(), o.getState());
		if (session == null || geTracker == null)
		{
			// The account is not open yet (login replay). Keep the real offers and apply them once it is.
			if (!empty && pendingOffers.size() < MAX_PENDING_OFFERS)
			{
				pendingOffers.add(view);
			}
			return;
		}
		applyOffer(view, loginTicks <= REPLAY_TICKS, Instant.now());
	}

	private void applyOffer(GeTracker.OfferView view, boolean replay, Instant now)
	{
		GeTracker t = geTracker;
		if (t != null)
		{
			t.onOffer(view, client.getGameState() == GameState.LOGGED_IN, replay, now,
				new GeTracker.TaxSettings(config.estimateTax(), config.taxPercent()));
		}
	}

	@Subscribe
	public void onStatChanged(StatChanged e)
	{
		Skill skill = e.getSkill();
		Integer prevXp = lastXp.put(skill, e.getXp());
		Integer prevLevel = lastLevel.put(skill, e.getLevel());
		AccountSession s = session;
		if (s == null || !config.trackXp() || prevXp == null)
		{
			return; // first sighting at login is only a baseline
		}
		Instant now = Instant.now();
		int gained = e.getXp() - prevXp;
		if (gained > 0)
		{
			s.recordXp(skill.getName(), gained, e.getXp(), e.getLevel(), now);
		}
		if (prevLevel != null && e.getLevel() > prevLevel)
		{
			s.recordLevelUp(event("LEVEL_UP", skill.getName() + " " + e.getLevel(), now), now);
		}
	}

	@Subscribe
	public void onLootReceived(LootReceived e)
	{
		AccountSession s = session;
		if (s == null || !config.trackLoot() || e.getName() == null)
		{
			return;
		}
		Instant now = Instant.now();
		Map<Integer, Integer> stacks = new LinkedHashMap<>();
		if (e.getItems() != null)
		{
			for (ItemStack st : e.getItems())
			{
				stacks.merge(st.getId(), st.getQuantity(), Integer::sum);
			}
		}
		LootRecord r = new LootRecord();
		r.time = now.toString();
		r.source = e.getName();
		r.type = e.getType() == null ? "UNKNOWN" : e.getType().name();
		r.combatLevel = e.getCombatLevel();
		r.kills = Math.max(1, e.getAmount());
		r.world = client.getWorld();
		r.pos = snapshotBuilder.position();
		for (Map.Entry<Integer, Integer> st : stacks.entrySet())
		{
			LootItem li = new LootItem();
			li.id = st.getKey();
			li.name = snapshotBuilder.itemName(li.id);
			li.qty = st.getValue();
			li.value = itemManager.getItemPrice(li.id) * li.qty;
			r.value += li.value;
			r.items.add(li);
		}
		s.recordLoot(r, now);
	}

	@Subscribe
	public void onActorDeath(ActorDeath e)
	{
		AccountSession s = session;
		if (s == null || !config.trackEvents() || e.getActor() != client.getLocalPlayer())
		{
			return;
		}
		Instant now = Instant.now();
		s.recordEvent(event("DEATH", "Died", now), now);
	}

	@Subscribe
	public void onChatMessage(ChatMessage e)
	{
		AccountSession s = session;
		if (s == null || !config.trackEvents() || e.getType() != ChatMessageType.GAMEMESSAGE)
		{
			return;
		}
		String msg = Text.removeTags(e.getMessage());
		Instant now = Instant.now();

		Matcher m = KILL_COUNT.matcher(msg);
		if (m.find())
		{
			try
			{
				s.recordKillCount(m.group(1), Integer.parseInt(m.group(2).replace(",", "")), now);
			}
			catch (NumberFormatException ignored)
			{
				// absurdly large number in a chat message: ignore
			}
			return;
		}
		m = COLLECTION_LOG.matcher(msg);
		if (m.find())
		{
			s.recordEvent(event("COLLECTION_LOG", m.group(1), now), now);
			return;
		}
		m = QUEST.matcher(msg);
		if (m.find())
		{
			s.recordEvent(event("QUEST_COMPLETE", m.group(1), now), now);
			return;
		}
		if (CLUE.matcher(msg).find())
		{
			s.recordEvent(event("CLUE_COMPLETE", msg, now), now);
			return;
		}
		if (PET.matcher(msg).find())
		{
			s.recordEvent(event("PET", msg, now), now);
		}
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged e)
	{
		if (config.trackBank())
		{
			snapshotBuilder.onItemContainerChanged(e, Instant.now());
		}
	}

	@Subscribe
	public void onConfigChanged(ConfigChanged e)
	{
		if (RuneGitConfig.GROUP.equals(e.getGroup()))
		{
			executor.execute(this::refreshStatus);
		}
	}

	private GameEvent event(String type, String text, Instant now)
	{
		GameEvent ev = new GameEvent();
		ev.time = now.toString();
		ev.type = type;
		ev.text = text;
		ev.world = client.getWorld();
		ev.pos = snapshotBuilder.position();
		return ev;
	}
}
