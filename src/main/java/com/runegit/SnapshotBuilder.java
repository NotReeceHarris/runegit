package com.runegit;

import com.runegit.data.Models;
import com.runegit.data.Models.Pos;
import com.runegit.data.Models.WealthSample;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.Client;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.Quest;
import net.runelite.api.Skill;
import net.runelite.api.WorldView;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.game.ItemManager;

/**
 * Reads game state into plain maps/POJOs. Everything here touches the client, so it must be called on the client
 * thread; the results are handed to a background thread for writing.
 */
@Singleton
public class SnapshotBuilder
{
	private static final String[] ACCOUNT_TYPES = {
		"NORMAL", "IRONMAN", "ULTIMATE_IRONMAN", "HARDCORE_IRONMAN", "GROUP_IRONMAN", "HARDCORE_GROUP_IRONMAN"
	};

	private final Client client;
	private final ItemManager itemManager;

	private final Map<Integer, Integer> bank = new HashMap<>();
	private long bankValue;
	private boolean bankKnown;
	private boolean bankDirty;
	private Instant bankUpdated;

	@Inject
	SnapshotBuilder(Client client, ItemManager itemManager)
	{
		this.client = client;
		this.itemManager = itemManager;
	}

	// ------------------------------------------------------------------ bank

	public void onItemContainerChanged(ItemContainerChanged e, Instant now)
	{
		if (e.getContainerId() != InventoryID.BANK)
		{
			return;
		}
		bank.clear();
		long value = 0;
		for (Item item : e.getItemContainer().getItems())
		{
			if (item.getId() <= 0 || item.getQuantity() <= 0)
			{
				continue;
			}
			bank.merge(item.getId(), item.getQuantity(), Integer::sum);
			value += itemManager.getItemPrice(item.getId()) * item.getQuantity();
		}
		bankValue = value;
		bankKnown = true;
		bankDirty = true;
		bankUpdated = now;
	}

	/** Returns the bank file contents if the bank changed since the last call, else null. */
	public Map<String, Object> takeBankFile()
	{
		if (!bankKnown || !bankDirty)
		{
			return null;
		}
		bankDirty = false;
		List<Map<String, Object>> items = new ArrayList<>();
		for (Map.Entry<Integer, Integer> e : bank.entrySet())
		{
			long price = itemManager.getItemPrice(e.getKey());
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", e.getKey());
			m.put("name", itemName(e.getKey()));
			m.put("qty", e.getValue());
			m.put("price", price);
			m.put("value", price * e.getValue());
			items.add(m);
		}
		items.sort((a, b) -> Long.compare((Long) b.get("value"), (Long) a.get("value")));
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("schemaVersion", Models.SCHEMA);
		out.put("updated", bankUpdated.toString());
		out.put("totalValue", bankValue);
		out.put("itemCount", items.size());
		out.put("items", items);
		return out;
	}

	// ------------------------------------------------------------------ helpers

	public String itemName(int id)
	{
		try
		{
			return itemManager.getItemComposition(id).getName();
		}
		catch (RuntimeException ex)
		{
			return "item " + id;
		}
	}

	public Pos position()
	{
		Player p = client.getLocalPlayer();
		if (p == null)
		{
			return null;
		}
		boolean instanced = isInstance();
		WorldPoint wp = instanced && p.getLocalLocation() != null
			? WorldPoint.fromLocalInstance(client, p.getLocalLocation())
			: p.getWorldLocation();
		if (wp == null)
		{
			return null;
		}
		Pos pos = new Pos();
		pos.x = wp.getX();
		pos.y = wp.getY();
		pos.plane = wp.getPlane();
		pos.region = wp.getRegionID();
		pos.instanced = instanced;
		return pos;
	}

	private boolean isInstance()
	{
		WorldView wv = client.getTopLevelWorldView();
		return wv != null && wv.isInstance();
	}

	private List<Map<String, Object>> items(ItemContainer c)
	{
		List<Map<String, Object>> out = new ArrayList<>();
		if (c == null)
		{
			return out;
		}
		for (Item item : c.getItems())
		{
			if (item.getId() <= 0 || item.getQuantity() <= 0)
			{
				continue;
			}
			Map<String, Object> m = new LinkedHashMap<>();
			m.put("id", item.getId());
			m.put("name", itemName(item.getId()));
			m.put("qty", item.getQuantity());
			out.add(m);
		}
		return out;
	}

	private long value(ItemContainer c)
	{
		long total = 0;
		if (c != null)
		{
			for (Item item : c.getItems())
			{
				if (item.getId() > 0 && item.getQuantity() > 0)
				{
					total += itemManager.getItemPrice(item.getId()) * item.getQuantity();
				}
			}
		}
		return total;
	}

	private static long coins(ItemContainer c)
	{
		long total = 0;
		if (c != null)
		{
			for (Item item : c.getItems())
			{
				if (item.getId() == ItemID.COINS)
				{
					total += item.getQuantity();
				}
			}
		}
		return total;
	}

	/** Estimate of what is tied up in GE slots: coins reserved/owed for buys, items/proceeds for sells. */
	private long geValue()
	{
		long total = 0;
		GrandExchangeOffer[] offers = client.getGrandExchangeOffers();
		if (offers == null)
		{
			return 0;
		}
		for (GrandExchangeOffer o : offers)
		{
			if (o == null || o.getState() == GrandExchangeOfferState.EMPTY || o.getItemId() <= 0)
			{
				continue;
			}
			long unit = itemManager.getItemPrice(o.getItemId());
			long sold = o.getQuantitySold();
			long left = o.getTotalQuantity() - sold;
			GrandExchangeOfferState st = o.getState();
			boolean buy = st == GrandExchangeOfferState.BUYING || st == GrandExchangeOfferState.BOUGHT
				|| st == GrandExchangeOfferState.CANCELLED_BUY;
			if (buy)
			{
				total += sold * unit + left * o.getPrice() + (sold * o.getPrice() - o.getSpent());
			}
			else
			{
				total += left * unit + o.getSpent();
			}
		}
		return total;
	}

	public WealthSample wealth(Instant now)
	{
		ItemContainer inv = client.getItemContainer(InventoryID.INV);
		ItemContainer worn = client.getItemContainer(InventoryID.WORN);
		WealthSample w = new WealthSample();
		w.time = now.toString();
		w.inventory = value(inv);
		w.equipment = value(worn);
		w.bank = bankKnown ? bankValue : 0;
		w.geOffers = geValue();
		w.coins = coins(inv) + (bankKnown ? bank.getOrDefault(ItemID.COINS, 0) : 0);
		w.total = w.inventory + w.equipment + w.bank + w.geOffers;
		return w;
	}

	// ------------------------------------------------------------------ snapshot

	public Map<String, Object> snapshot(String account, Instant now)
	{
		Map<String, Object> m = new LinkedHashMap<>();
		Player player = client.getLocalPlayer();
		m.put("schemaVersion", Models.SCHEMA);
		m.put("updated", now.toString());
		m.put("loggedIn", true);
		m.put("account", account);
		int type = client.getVarbitValue(VarbitID.IRONMAN);
		m.put("accountType", type >= 0 && type < ACCOUNT_TYPES.length ? ACCOUNT_TYPES[type] : "UNKNOWN");
		m.put("world", client.getWorld());
		m.put("position", position());
		m.put("combatLevel", player == null ? 0 : player.getCombatLevel());
		m.put("totalLevel", client.getTotalLevel());
		m.put("questPoints", client.getVarpValue(VarPlayerID.QP));

		Map<String, Object> skills = new LinkedHashMap<>();
		long totalXp = 0;
		for (Skill s : Skill.values())
		{
			Map<String, Object> sm = new LinkedHashMap<>();
			sm.put("level", client.getRealSkillLevel(s));
			sm.put("boosted", client.getBoostedSkillLevel(s));
			sm.put("xp", client.getSkillExperience(s));
			totalXp += client.getSkillExperience(s);
			skills.put(s.getName(), sm);
		}
		m.put("totalXp", totalXp);
		m.put("skills", skills);

		Map<String, Object> vitals = new LinkedHashMap<>();
		vitals.put("hitpoints", client.getBoostedSkillLevel(Skill.HITPOINTS));
		vitals.put("maxHitpoints", client.getRealSkillLevel(Skill.HITPOINTS));
		vitals.put("prayer", client.getBoostedSkillLevel(Skill.PRAYER));
		vitals.put("maxPrayer", client.getRealSkillLevel(Skill.PRAYER));
		vitals.put("runEnergyPercent", client.getEnergy() / 100.0);
		vitals.put("specialAttackPercent", client.getVarpValue(VarPlayerID.SA_ENERGY) / 10.0);
		vitals.put("weight", client.getWeight());
		m.put("vitals", vitals);

		WealthSample w = wealth(now);
		Map<String, Object> wealth = new LinkedHashMap<>();
		wealth.put("coins", w.coins);
		wealth.put("inventory", w.inventory);
		wealth.put("equipment", w.equipment);
		wealth.put("bank", w.bank);
		wealth.put("bankLastUpdated", bankUpdated == null ? null : bankUpdated.toString());
		wealth.put("geOffers", w.geOffers);
		wealth.put("total", w.total);
		m.put("wealth", wealth);

		m.put("inventory", items(client.getItemContainer(InventoryID.INV)));
		Map<String, Object> equipment = new LinkedHashMap<>();
		ItemContainer worn = client.getItemContainer(InventoryID.WORN);
		if (worn != null)
		{
			for (EquipmentInventorySlot slot : EquipmentInventorySlot.values())
			{
				Item item = worn.getItem(slot.getSlotIdx());
				if (item != null && item.getId() > 0)
				{
					Map<String, Object> im = new LinkedHashMap<>();
					im.put("id", item.getId());
					im.put("name", itemName(item.getId()));
					im.put("qty", item.getQuantity());
					equipment.put(slot.name(), im);
				}
			}
		}
		m.put("equipment", equipment);

		List<Map<String, Object>> offers = new ArrayList<>();
		GrandExchangeOffer[] geOffers = client.getGrandExchangeOffers();
		for (int i = 0; geOffers != null && i < geOffers.length; i++)
		{
			GrandExchangeOffer o = geOffers[i];
			if (o == null || o.getState() == GrandExchangeOfferState.EMPTY)
			{
				continue;
			}
			Map<String, Object> om = new LinkedHashMap<>();
			om.put("slot", i);
			om.put("state", o.getState().name());
			om.put("itemId", o.getItemId());
			om.put("item", itemName(o.getItemId()));
			om.put("qty", o.getTotalQuantity());
			om.put("filled", o.getQuantitySold());
			om.put("price", o.getPrice());
			om.put("spent", o.getSpent());
			offers.add(om);
		}
		m.put("geOffers", offers);
		return m;
	}

	/** Deliberately has no timestamp, so the file only changes (and is only pushed) when a quest state changes. */
	public Map<String, Object> quests()
	{
		Map<String, String> states = new TreeMap<>();
		for (Quest q : Quest.values())
		{
			states.put(q.getName(), q.getState(client).name());
		}
		Map<String, Object> out = new LinkedHashMap<>();
		out.put("schemaVersion", Models.SCHEMA);
		out.put("questPoints", client.getVarpValue(VarPlayerID.QP));
		out.put("quests", states);
		return out;
	}
}
