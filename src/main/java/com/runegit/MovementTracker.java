package com.runegit;

/**
 * Counts steps from one game tick to the next. Walking moves 1 tile per tick and running 2, so a move of up to 2 tiles
 * is counted as that many steps; anything bigger is a teleport (or an instance/region change) and is counted
 * separately instead of inflating the step count.
 */
public class MovementTracker
{
	/** Largest per-tick move that still counts as walking/running. */
	static final int MAX_STEP_PER_TICK = 2;

	public static class Result
	{
		public final int steps;
		public final boolean teleported;

		Result(int steps, boolean teleported)
		{
			this.steps = steps;
			this.teleported = teleported;
		}
	}

	private static final Result NONE = new Result(0, false);

	private boolean has;
	private int lastX;
	private int lastY;

	/** Forget the previous position (call on login, so the first tick is not counted as a teleport). */
	public void reset()
	{
		has = false;
	}

	public Result onTick(int x, int y)
	{
		if (!has)
		{
			has = true;
			lastX = x;
			lastY = y;
			return NONE;
		}
		int dist = Math.max(Math.abs(x - lastX), Math.abs(y - lastY));
		lastX = x;
		lastY = y;
		if (dist == 0)
		{
			return NONE;
		}
		if (dist <= MAX_STEP_PER_TICK)
		{
			return new Result(dist, false);
		}
		return new Result(0, true);
	}
}
